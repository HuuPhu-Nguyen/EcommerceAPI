package com.phu.ecommerceapi.order.application;

import java.util.List;
import java.util.UUID;

public interface OrderPersistencePort {

    /**
     * Locks the order until the transaction ends and returns whether it is still awaiting payment.
     * Starting a payment takes the same lock.
     */
    boolean lockIfAwaitingPayment(UUID orderId);

    void cancel(UUID orderId);

    List<ReservedOrderItem> findReservedItems(UUID orderId);
}
