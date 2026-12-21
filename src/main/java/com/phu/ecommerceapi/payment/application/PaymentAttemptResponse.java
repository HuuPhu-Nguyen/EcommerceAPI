package com.phu.ecommerceapi.payment.application;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentAttemptResponse(
        UUID paymentId,
        UUID orderId,
        String provider,
        String status,
        String providerStatus,
        String providerPaymentId,
        String failureCode,
        String message,
        BigDecimal amount,
        String currency
) {

    public static PaymentAttemptResponse from(PaymentAttemptView payment) {
        return new PaymentAttemptResponse(
                payment.paymentId(),
                payment.orderId(),
                payment.providerCode(),
                payment.status().name(),
                payment.providerStatus(),
                payment.providerPaymentId(),
                payment.failureCode(),
                payment.providerMessage(),
                payment.amount(),
                payment.currency()
        );
    }
}
