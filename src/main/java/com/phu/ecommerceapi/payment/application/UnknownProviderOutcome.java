package com.phu.ecommerceapi.payment.application;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A payment or refund we sent to a provider without learning how it ended.
 *
 * @param providerPaymentId for a refund, the provider's id of the payment being refunded
 */
public record UnknownProviderOutcome(
        UUID id,
        String providerCode,
        String providerPaymentId,
        OffsetDateTime attemptedAt
) {
}
