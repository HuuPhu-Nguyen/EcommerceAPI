package com.phu.ecommerceapi.payment.domain;

/**
 * Why a payment attempt may not start. Apart from {@link #NOT_OWNER}, each is a conflict with the order's state.
 */
public enum PaymentRefusal {
    NOT_OWNER("Order does not belong to current user"),
    ORDER_NOT_PAYABLE("Order is not payable"),
    TOTAL_NOT_POSITIVE("Order total must be positive"),
    ATTEMPT_IN_PROGRESS("Order already has a payment attempt in progress"),
    OUTCOME_UNKNOWN("Order has a payment attempt with unknown provider outcome"),
    ALREADY_PAID("Order already has a successful payment");

    private final String message;

    PaymentRefusal(String message) {
        this.message = message;
    }

    public String message() {
        return message;
    }
}
