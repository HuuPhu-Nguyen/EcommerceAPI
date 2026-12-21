package com.phu.ecommerceapi.payment.domain;

import com.phu.ecommerceapi.order.domain.OrderStatus;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What the payment rules need to know about an order before a payment attempt may start.
 */
public record OrderForPayment(
        UUID orderId,
        long ownerCustomerId,
        OrderStatus status,
        BigDecimal total,
        String currency,
        Set<PaymentStatus> earlierAttemptStatuses
) {

    private static final Set<PaymentStatus> PAID = Set.of(
            PaymentStatus.PROVIDER_SUCCEEDED_LEDGER_PENDING,
            PaymentStatus.SUCCEEDED,
            PaymentStatus.REFUNDED
    );

    public OrderForPayment {
        Objects.requireNonNull(orderId, "order id is required");
        Objects.requireNonNull(status, "order status is required");
        earlierAttemptStatuses = Set.copyOf(earlierAttemptStatuses);
    }

    /**
     * Returns why this customer may not start a payment for the order, or nothing if they may.
     */
    public Optional<PaymentRefusal> refusalFor(long customerId) {
        if (ownerCustomerId != customerId) {
            return Optional.of(PaymentRefusal.NOT_OWNER);
        }
        if (status != OrderStatus.PENDING_PAYMENT) {
            return Optional.of(PaymentRefusal.ORDER_NOT_PAYABLE);
        }
        if (total == null || total.signum() <= 0) {
            return Optional.of(PaymentRefusal.TOTAL_NOT_POSITIVE);
        }
        if (earlierAttemptStatuses.contains(PaymentStatus.PENDING)) {
            return Optional.of(PaymentRefusal.ATTEMPT_IN_PROGRESS);
        }
        // The provider may still have charged the earlier attempt, so another one could charge twice.
        if (earlierAttemptStatuses.contains(PaymentStatus.PROVIDER_TIMEOUT)) {
            return Optional.of(PaymentRefusal.OUTCOME_UNKNOWN);
        }
        if (earlierAttemptStatuses.stream().anyMatch(PAID::contains)) {
            return Optional.of(PaymentRefusal.ALREADY_PAID);
        }
        return Optional.empty();
    }
}
