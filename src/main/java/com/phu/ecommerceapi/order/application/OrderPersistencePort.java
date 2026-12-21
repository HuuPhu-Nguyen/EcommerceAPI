package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.shared.api.PageResponse;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderPersistencePort {

    /**
     * Locks the order until the transaction ends and returns whether it is still awaiting payment.
     * Starting a payment takes the same lock.
     */
    boolean lockIfAwaitingPayment(UUID orderId);

    void cancel(UUID orderId);

    List<ReservedOrderItem> findReservedItems(UUID orderId);

    Optional<OrderResponse> findOrder(UUID orderId);

    /**
     * Returns one page of the customer's orders, newest first.
     */
    PageResponse<OrderSummaryResponse> findCustomerOrders(long customerId, int page, int size);
}
