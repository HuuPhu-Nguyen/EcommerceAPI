package com.phu.ecommerceapi.payment.application;

import java.util.Objects;

public record ProviderWebhookResult(
        ProviderWebhookOutcome outcome,
        ProviderWebhookResponse response
) {

    public ProviderWebhookResult {
        Objects.requireNonNull(outcome, "provider webhook outcome is required");
        Objects.requireNonNull(response, "provider webhook response is required");
    }
}
