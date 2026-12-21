package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.order.domain.OrderStatus;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

public record OrderSummaryResponse(
        UUID orderId,
        OrderStatus status,
        BigDecimal total,
        String currency,
        OffsetDateTime createdAt
) {
}
