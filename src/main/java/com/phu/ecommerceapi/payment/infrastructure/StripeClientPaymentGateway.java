package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.config.AppProperties;
import com.phu.ecommerceapi.payment.application.PaymentProviderTimeoutException;
import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.CardException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.model.Refund;
import com.stripe.model.StripeError;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.RefundCreateParams;

import java.util.Locale;

final class StripeClientPaymentGateway implements StripePaymentGateway {

    private final StripePaymentIntentClient paymentIntentClient;
    private final StripeRefundClient refundClient;
    private final StripeRequestOptionsFactory requestOptionsFactory;

    StripeClientPaymentGateway(
            StripePaymentIntentClient paymentIntentClient,
            StripeRefundClient refundClient,
            AppProperties appProperties
    ) {
        this.paymentIntentClient = paymentIntentClient;
        this.refundClient = refundClient;
        this.requestOptionsFactory = new StripeRequestOptionsFactory(appProperties);
    }

    @Override
    public StripePaymentIntentResult createPaymentIntent(StripePaymentIntentCreateRequest request) {
        try {
            PaymentIntent paymentIntent = paymentIntentClient.create(createParams(request), requestOptions(request));
            return new StripePaymentIntentResult(
                    paymentIntent.getId(),
                    paymentIntent.getStatus(),
                    failureCode(paymentIntent)
            );
        } catch (ApiConnectionException exception) {
            throw new PaymentProviderTimeoutException(
                    "Stripe payment provider timed out for payment " + request.paymentId()
            );
        } catch (StripeException exception) {
            String failureCode = failureCode(exception);
            if (mayHaveGoneThrough(exception)) {
                throw new PaymentProviderTimeoutException(
                        "Stripe did not confirm payment " + request.paymentId() + ": " + failureCode
                );
            }
            throw new StripePaymentGatewayException(
                    failureCode,
                    "Stripe payment failed: " + failureCode,
                    exception
            );
        }
    }

    @Override
    public StripeRefundResult createRefund(StripeRefundCreateRequest request) {
        try {
            Refund refund = refundClient.create(refundParams(request), requestOptions(request.idempotencyKey()));
            return new StripeRefundResult(
                    refund.getId(),
                    refund.getStatus(),
                    normalizeFailureCode(refund.getFailureReason(), refund.getStatus(), "refund_failed")
            );
        } catch (ApiConnectionException exception) {
            throw new PaymentProviderTimeoutException(
                    "Stripe refund provider timed out for payment " + request.paymentId()
            );
        } catch (StripeException exception) {
            String failureCode = failureCode(exception);
            if (mayHaveGoneThrough(exception)) {
                throw new PaymentProviderTimeoutException(
                        "Stripe did not confirm refund " + request.refundId() + ": " + failureCode
                );
            }
            throw new StripePaymentGatewayException(
                    failureCode,
                    "Stripe refund failed: " + failureCode,
                    exception
            );
        }
    }

    /**
     * Only a 4xx rules out that the money moved. After a server error or an unreadable answer it
     * may have, and a conflict means that an earlier copy of the same request is still running.
     */
    private boolean mayHaveGoneThrough(StripeException exception) {
        Integer status = exception.getStatusCode();
        return status == null || status < 400 || status >= 500 || status == 409;
    }

    private PaymentIntentCreateParams createParams(StripePaymentIntentCreateRequest request) {
        return PaymentIntentCreateParams.builder()
                .setAmount(request.amountMinorUnits())
                .setCurrency(request.currency())
                .setPaymentMethod(request.paymentMethodToken())
                .setConfirm(true)
                .addPaymentMethodType("card")
                .putAllMetadata(request.metadata())
                .build();
    }

    private RefundCreateParams refundParams(StripeRefundCreateRequest request) {
        return RefundCreateParams.builder()
                .setPaymentIntent(request.paymentIntentId())
                .setAmount(request.amountMinorUnits())
                .putAllMetadata(request.metadata())
                .build();
    }

    private RequestOptions requestOptions(StripePaymentIntentCreateRequest request) {
        return requestOptions(request.idempotencyKey());
    }

    private RequestOptions requestOptions(String idempotencyKey) {
        return requestOptionsFactory.requestOptions(idempotencyKey);
    }

    private String failureCode(PaymentIntent paymentIntent) {
        StripeError error = paymentIntent.getLastPaymentError();
        if (error == null) {
            return null;
        }
        return normalizeFailureCode(error.getDeclineCode(), error.getCode(), "payment_failed");
    }

    private String failureCode(StripeException exception) {
        if (exception instanceof CardException cardException) {
            return normalizeFailureCode(
                    cardException.getDeclineCode(),
                    cardException.getCode(),
                    "card_error"
            );
        }
        if (exception.getStatusCode() != null) {
            return normalizeFailureCode(exception.getCode(), "api_" + exception.getStatusCode(), "api_error");
        }
        return normalizeFailureCode(exception.getCode(), exception.getClass().getSimpleName(), "api_error");
    }

    private String normalizeFailureCode(String preferredCode, String fallbackCode, String defaultCode) {
        String code = firstText(preferredCode, fallbackCode, defaultCode);
        StringBuilder normalized = new StringBuilder("stripe_");
        for (char character : code.trim().toLowerCase(Locale.ROOT).toCharArray()) {
            if ((character >= 'a' && character <= 'z') || (character >= '0' && character <= '9')) {
                normalized.append(character);
            } else {
                normalized.append('_');
            }
        }
        return normalized.toString().replaceAll("_+", "_");
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "unknown";
    }
}
