package com.phu.ecommerceapi.payment.domain;

/**
 * Why a refund attempt may not start. Apart from {@link #NOT_OWNER}, each is a conflict with the payment's state.
 */
public enum RefundRefusal {
    NOT_OWNER("Payment does not belong to current user"),
    PAYMENT_NOT_REFUNDABLE("Payment is not refundable"),
    ORDER_NOT_REFUNDABLE("Order is not refundable"),
    MISSING_PROVIDER_CONFIRMATION("Payment is missing provider confirmation"),
    AMOUNT_NOT_POSITIVE("Refund amount must be positive"),
    ALREADY_REFUNDING("Payment already has a refund");

    private final String message;

    RefundRefusal(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
