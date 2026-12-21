package com.phu.ecommerceapi.payment.application;

import com.phu.ecommerceapi.payment.domain.PaymentForRefund;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RefundAttemptPersistencePort {

    Optional<PaymentForRefund> findPaymentForRefund(UUID paymentId);

    /**
     * Locks the payment until the transaction ends, so no other refund attempt for it can start meanwhile.
     */
    Optional<PaymentForRefund> lockPaymentForRefund(UUID paymentId);

    RefundAttemptSnapshot createRefund(
            UUID paymentId,
            String idempotencyKey,
            String providerIdempotencyKey,
            String reason
    );

    RefundAttemptUpdate recordProviderRefundSucceeded(UUID refundId, PaymentRefundProviderResult providerResult);

    RefundAttemptUpdate finalizeProviderSucceededRefund(UUID refundId);

    RefundAttemptUpdate markFailed(UUID refundId, PaymentRefundProviderResult providerResult);

    RefundAttemptUpdate markPending(UUID refundId, PaymentRefundProviderResult providerResult);

    RefundAttemptUpdate markProviderTimeout(UUID refundId, String message);

    Optional<RefundAttemptView> findAttempt(UUID refundId);

    Optional<RefundWebhookAttempt> findForProviderWebhook(
            String providerCode,
            UUID refundId,
            String providerRefundId
    );

    List<UnknownProviderOutcome> findUnknownOutcomes(int limit);
}
