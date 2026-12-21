package com.phu.ecommerceapi.payment.application;

import com.phu.ecommerceapi.payment.domain.OrderForPayment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentAttemptPersistencePort {

    Optional<OrderForPayment> findOrderForPayment(UUID orderId);

    /**
     * Locks the order until the transaction ends, so no other payment attempt for it can start meanwhile.
     */
    Optional<OrderForPayment> lockOrderForPayment(UUID orderId);

    PaymentAttemptSnapshot createAttempt(
            UUID orderId,
            String idempotencyKey,
            String providerCode,
            String providerIdempotencyKey
    );

    PaymentAttemptUpdate recordProviderSucceeded(UUID paymentId, PaymentProviderResult providerResult);

    PaymentAttemptUpdate finalizeProviderSucceededPayment(UUID paymentId);

    PaymentAttemptUpdate markFailed(UUID paymentId, PaymentProviderResult providerResult);

    PaymentAttemptUpdate markPending(UUID paymentId, PaymentProviderResult providerResult);

    PaymentAttemptUpdate markProviderTimeout(UUID paymentId, String message);

    Optional<PaymentAttemptView> findAttempt(UUID paymentId);

    Optional<PaymentWebhookAttempt> findForProviderWebhook(
            String providerCode,
            UUID paymentId,
            String providerPaymentId
    );

    List<UnknownProviderOutcome> findUnknownOutcomes(int limit);
}
