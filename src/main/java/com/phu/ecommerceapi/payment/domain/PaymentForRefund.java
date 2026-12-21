package com.phu.ecommerceapi.payment.domain;

import com.phu.ecommerceapi.order.domain.OrderStatus;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What the refund rules need to know about a payment before a refund attempt may start.
 */
public record PaymentForRefund(
        UUID paymentId,
        long ownerCustomerId,
        PaymentStatus status,
        OrderStatus orderStatus,
        String providerCode,
        boolean providerConfirmed,
        BigDecimal amount,
        Set<RefundStatus> earlierRefundStatuses
) {

    public PaymentForRefund {
        Objects.requireNonNull(paymentId, "payment id is required");
        Objects.requireNonNull(status, "payment status is required");
        Objects.requireNonNull(orderStatus, "order status is required");
        earlierRefundStatuses = Set.copyOf(earlierRefundStatuses);
    }

    /**
     * Returns why this customer may not start a refund of the payment, or nothing if they may.
     */
    public Optional<RefundRefusal> refusalFor(long customerId) {
        if (ownerCustomerId != customerId) {
            return Optional.of(RefundRefusal.NOT_OWNER);
        }
        if (status != PaymentStatus.SUCCEEDED) {
            return Optional.of(RefundRefusal.PAYMENT_NOT_REFUNDABLE);
        }
        if (orderStatus != OrderStatus.PAID) {
            return Optional.of(RefundRefusal.ORDER_NOT_REFUNDABLE);
        }
        if (!providerConfirmed) {
            return Optional.of(RefundRefusal.MISSING_PROVIDER_CONFIRMATION);
        }
        if (amount == null || amount.signum() <= 0) {
            return Optional.of(RefundRefusal.AMOUNT_NOT_POSITIVE);
        }
        // A failed refund moved no money, so it does not block a retry; any other refund does.
        if (earlierRefundStatuses.stream().anyMatch(earlier -> earlier != RefundStatus.FAILED)) {
            return Optional.of(RefundRefusal.ALREADY_REFUNDING);
        }
        return Optional.empty();
    }
}
