package com.phu.ecommerceapi.payment.api;

import com.phu.ecommerceapi.payment.application.ProviderWebhookOutcome;
import org.springframework.http.HttpStatus;

/**
 * The status a provider gets back for a webhook. Providers send a webhook again until they get a 2xx.
 */
final class WebhookHttpStatus {

    private WebhookHttpStatus() {
    }

    static HttpStatus of(ProviderWebhookOutcome outcome) {
        return switch (outcome) {
            case HANDLED -> HttpStatus.OK;
            case NEEDS_FOLLOW_UP -> HttpStatus.ACCEPTED;
            case NOT_AUTHENTIC -> HttpStatus.FORBIDDEN;
            case EVENT_ID_REUSED -> HttpStatus.CONFLICT;
        };
    }
}
