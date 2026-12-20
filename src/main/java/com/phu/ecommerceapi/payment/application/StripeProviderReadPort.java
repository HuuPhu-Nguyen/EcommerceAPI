package com.phu.ecommerceapi.payment.application;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface StripeProviderReadPort {

    Optional<StripePaymentIntentSnapshot> fetchPaymentIntent(String providerPaymentId);

    Optional<StripeRefundSnapshot> fetchRefund(String providerRefundId);

    /**
     * Finds the PaymentIntent of one of our payments when we never received its Stripe id.
     */
    Optional<StripePaymentIntentSnapshot> findPaymentIntent(UUID paymentId, OffsetDateTime attemptedAt);

    /**
     * Finds one of our refunds when we never received its Stripe id.
     */
    Optional<StripeRefundSnapshot> findRefund(UUID refundId, String providerPaymentId);
}
