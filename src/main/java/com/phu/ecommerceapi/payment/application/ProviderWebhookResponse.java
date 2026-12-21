package com.phu.ecommerceapi.payment.application;

public record ProviderWebhookResponse(
        String providerEventId,
        String status,
        String message
) {
}
