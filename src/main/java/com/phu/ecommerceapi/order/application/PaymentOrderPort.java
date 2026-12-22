package com.phu.ecommerceapi.order.application;

import java.util.Optional;
import java.util.UUID;

/**
 * How the payment module reads, locks and updates orders. Every method runs in the caller's transaction, so a
 * payment and the order status it changes are committed together.
 */
public interface PaymentOrderPort {

    Optional<PaymentOrderSnapshot> find(UUID orderId);

    /**
     * Locks the order until the transaction ends, then reads it. Expiring an unpaid order takes the same lock.
     */
    Optional<PaymentOrderSnapshot> lock(UUID orderId);

    void markPaid(UUID orderId);

    void markRefunded(UUID orderId);
}
