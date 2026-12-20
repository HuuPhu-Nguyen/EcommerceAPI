package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.config.AppProperties;
import com.phu.ecommerceapi.payment.application.StripePaymentIntentSnapshot;
import com.phu.ecommerceapi.payment.application.StripeProviderReadPort;
import com.phu.ecommerceapi.payment.application.StripeRefundSnapshot;
import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.model.Refund;
import com.stripe.model.StripeError;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentListParams;
import com.stripe.param.RefundListParams;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
@ConditionalOnBean(StripeClient.class)
class StripeProviderReadAdapter implements StripeProviderReadPort {

    // Generous, so that a wrong clock on our side cannot hide a payment that exists.
    private static final Duration LOOKUP_MARGIN = Duration.ofHours(1);
    private static final long LOOKUP_PAGE_SIZE = 100;

    private final StripeClient stripeClient;
    private final StripeRequestOptionsFactory requestOptionsFactory;

    StripeProviderReadAdapter(StripeClient stripeClient, AppProperties appProperties) {
        this.stripeClient = stripeClient;
        this.requestOptionsFactory = new StripeRequestOptionsFactory(appProperties);
    }

    @Override
    public Optional<StripePaymentIntentSnapshot> fetchPaymentIntent(String providerPaymentId) {
        try {
            return Optional.of(snapshot(stripeClient.v1()
                    .paymentIntents()
                    .retrieve(providerPaymentId, requestOptions())));
        } catch (StripeException exception) {
            if (isNotFound(exception)) {
                return Optional.empty();
            }
            throw new IllegalStateException("Stripe PaymentIntent read failed: " + failureCode(exception), exception);
        }
    }

    @Override
    public Optional<StripeRefundSnapshot> fetchRefund(String providerRefundId) {
        try {
            return Optional.of(snapshot(stripeClient.v1()
                    .refunds()
                    .retrieve(providerRefundId, requestOptions())));
        } catch (StripeException exception) {
            if (isNotFound(exception)) {
                return Optional.empty();
            }
            throw new IllegalStateException("Stripe refund read failed: " + failureCode(exception), exception);
        }
    }

    // Uses the list API because Stripe's search lags behind: finding nothing there proves nothing.
    @Override
    public Optional<StripePaymentIntentSnapshot> findPaymentIntent(UUID paymentId, OffsetDateTime attemptedAt) {
        PaymentIntentListParams params = PaymentIntentListParams.builder()
                .setCreated(PaymentIntentListParams.Created.builder()
                        .setGte(attemptedAt.minus(LOOKUP_MARGIN).toEpochSecond())
                        .setLte(attemptedAt.plus(LOOKUP_MARGIN).toEpochSecond())
                        .build())
                .setLimit(LOOKUP_PAGE_SIZE)
                .build();
        try {
            for (PaymentIntent paymentIntent : stripeClient.v1()
                    .paymentIntents()
                    .list(params, requestOptions())
                    .autoPagingIterable()) {
                if (isOurs(paymentIntent.getMetadata(), StripePaymentProvider.PAYMENT_ID_METADATA_KEY, paymentId)) {
                    return Optional.of(snapshot(paymentIntent));
                }
            }
            return Optional.empty();
        } catch (StripeException exception) {
            throw new IllegalStateException("Stripe PaymentIntent lookup failed: " + failureCode(exception), exception);
        }
    }

    @Override
    public Optional<StripeRefundSnapshot> findRefund(UUID refundId, String providerPaymentId) {
        RefundListParams params = RefundListParams.builder()
                .setPaymentIntent(providerPaymentId)
                .setLimit(LOOKUP_PAGE_SIZE)
                .build();
        try {
            for (Refund refund : stripeClient.v1()
                    .refunds()
                    .list(params, requestOptions())
                    .autoPagingIterable()) {
                if (isOurs(refund.getMetadata(), StripePaymentProvider.REFUND_ID_METADATA_KEY, refundId)) {
                    return Optional.of(snapshot(refund));
                }
            }
            return Optional.empty();
        } catch (StripeException exception) {
            throw new IllegalStateException("Stripe refund lookup failed: " + failureCode(exception), exception);
        }
    }

    private boolean isOurs(Map<String, String> metadata, String key, UUID id) {
        return metadata != null && id.toString().equals(metadata.get(key));
    }

    private StripePaymentIntentSnapshot snapshot(PaymentIntent paymentIntent) {
        return new StripePaymentIntentSnapshot(
                paymentIntent.getId(),
                paymentIntent.getStatus(),
                failureCode(paymentIntent),
                "Stripe PaymentIntent current status is " + paymentIntent.getStatus()
        );
    }

    private StripeRefundSnapshot snapshot(Refund refund) {
        return new StripeRefundSnapshot(
                refund.getId(),
                refund.getStatus(),
                normalizeFailureCode(refund.getFailureReason(), refund.getStatus(), "refund_failed"),
                "Stripe refund current status is " + refund.getStatus()
        );
    }

    private RequestOptions requestOptions() {
        return requestOptionsFactory.requestOptions();
    }

    private String failureCode(PaymentIntent paymentIntent) {
        StripeError error = paymentIntent.getLastPaymentError();
        if (error == null) {
            return null;
        }
        return normalizeFailureCode(error.getDeclineCode(), error.getCode(), "payment_failed");
    }

    private String failureCode(StripeException exception) {
        if (exception.getStatusCode() != null) {
            return normalizeFailureCode(exception.getCode(), "api_" + exception.getStatusCode(), "api_error");
        }
        return normalizeFailureCode(exception.getCode(), exception.getClass().getSimpleName(), "api_error");
    }

    private boolean isNotFound(StripeException exception) {
        return Integer.valueOf(404).equals(exception.getStatusCode());
    }

    private String normalizeFailureCode(String... values) {
        String value = firstText(values);
        if (value == null) {
            return null;
        }
        StringBuilder normalized = new StringBuilder("stripe_");
        for (char character : value.toLowerCase(Locale.ROOT).toCharArray()) {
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
                return value.trim();
            }
        }
        return null;
    }
}
