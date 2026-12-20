package com.phu.ecommerceapi.payment.application;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface PaymentProvider {

    String providerCode();

    PaymentProviderCapabilities capabilities();

    PaymentProviderResult createPayment(PaymentProviderRequest request);

    PaymentRefundProviderResult refundPayment(PaymentRefundProviderRequest request);

    /**
     * Asks the provider what became of a payment whose outcome we never learned. Empty means it
     * answered and has no record of the payment. Throws if it cannot be asked.
     */
    Optional<PaymentProviderResult> findPayment(UUID paymentId, OffsetDateTime attemptedAt);

    /**
     * Does the same for a refund of the given provider payment.
     */
    Optional<PaymentRefundProviderResult> findRefund(UUID refundId, String providerPaymentId);
}
