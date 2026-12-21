package com.phu.ecommerceapi.payment.application;

/**
 * How handling a provider webhook ended. The controller turns it into the HTTP status, which tells the
 * provider whether to send the webhook again.
 */
public enum ProviderWebhookOutcome {
    /** Applied, ignored on purpose, or received before: the provider need not send it again. */
    HANDLED,
    /** Recorded but not applied, so reconciliation or an operator has to look at it. */
    NEEDS_FOLLOW_UP,
    /** The webhook could not be shown to come from the provider. */
    NOT_AUTHENTIC,
    /** The event id was already received with a different payload. */
    EVENT_ID_REUSED
}
