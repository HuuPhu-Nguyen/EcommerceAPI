package com.phu.ecommerceapi.payment.application;

/**
 * The HTTP response to a request sent with an Idempotency-Key. It is saved with the key, and a repeat of the
 * same request gets exactly this status and body back, which is why the use case and not the controller picks
 * the status.
 */
public record IdempotentResponse(
        int httpStatus,
        String responseBody
) {

    public IdempotentResponse {
        if (httpStatus < 100 || httpStatus > 599) {
            throw new IllegalArgumentException("HTTP status must be valid");
        }
        if (responseBody == null || responseBody.isBlank()) {
            throw new IllegalArgumentException("response body is required");
        }
    }
}
