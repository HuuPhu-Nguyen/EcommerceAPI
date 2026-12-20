package com.phu.ecommerceapi.payment.application;

/**
 * The provider did not tell us how a request ended: it timed out, or answered with an error that
 * does not rule out that the money moved. The request must not be repeated as a new one.
 */
public class PaymentProviderTimeoutException extends RuntimeException {

    public PaymentProviderTimeoutException(String message) {
        super(message);
    }
}
