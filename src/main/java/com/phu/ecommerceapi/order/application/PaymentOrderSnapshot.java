package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.order.domain.OrderStatus;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public record PaymentOrderSnapshot(
        UUID id,
        long customerId,
        OrderStatus status,
        BigDecimal totalAmount,
        String currency
) {

    public PaymentOrderSnapshot {
        Objects.requireNonNull(id, "payment order id is required");
        Objects.requireNonNull(status, "payment order status is required");
        Objects.requireNonNull(totalAmount, "payment order total is required");
        Objects.requireNonNull(currency, "payment order currency is required");
    }
}
