package com.phu.ecommerceapi.payment.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Finds out what became of payments and refunds whose outcome we never learned, and completes or
 * fails them accordingly. Webhooks usually do this sooner; this covers the ones that never arrive.
 */
@Service
public class ProviderOutcomeRecoveryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProviderOutcomeRecoveryService.class);
    private static final int BATCH_SIZE = 100;
    // Far longer than a request can keep running at the provider. Until then only a success is
    // final: a payment that is missing or looks failed may still go through.
    private static final Duration REQUEST_IS_OVER_AFTER = Duration.ofMinutes(15);
    private static final String NO_RECORD_CODE = "provider_has_no_record";
    private static final String NO_RECORD_MESSAGE = "The provider never received this request";

    private final PaymentAttemptPersistencePort paymentAttempts;
    private final RefundAttemptPersistencePort refundAttempts;
    private final PaymentAttemptService paymentAttemptService;
    private final RefundAttemptService refundAttemptService;
    private final PaymentProviderRegistry paymentProviderRegistry;

    public ProviderOutcomeRecoveryService(
            PaymentAttemptPersistencePort paymentAttempts,
            RefundAttemptPersistencePort refundAttempts,
            PaymentAttemptService paymentAttemptService,
            RefundAttemptService refundAttemptService,
            PaymentProviderRegistry paymentProviderRegistry
    ) {
        this.paymentAttempts = paymentAttempts;
        this.refundAttempts = refundAttempts;
        this.paymentAttemptService = paymentAttemptService;
        this.refundAttemptService = refundAttemptService;
        this.paymentProviderRegistry = paymentProviderRegistry;
    }

    public void recoverUnknownOutcomes() {
        for (UnknownProviderOutcome payment : paymentAttempts.findUnknownOutcomes(BATCH_SIZE)) {
            recover("payment", payment, this::recoverPayment);
        }
        for (UnknownProviderOutcome refund : refundAttempts.findUnknownOutcomes(BATCH_SIZE)) {
            recover("refund", refund, this::recoverRefund);
        }
    }

    private void recover(String kind, UnknownProviderOutcome unknown, Consumer<UnknownProviderOutcome> recovery) {
        try {
            recovery.accept(unknown);
        } catch (RuntimeException exception) {
            // Failing to ask is not an answer. The outcome stays unknown until a later run.
            LOGGER.warn("Could not find out what became of {} {}", kind, unknown.id(), exception);
        }
    }

    private void recoverPayment(UnknownProviderOutcome payment) {
        boolean requestIsOver = requestIsOver(payment);
        Optional<PaymentProviderResult> found = paymentProviderRegistry
                .resolveExistingProvider(payment.providerCode())
                .findPayment(payment.id(), payment.attemptedAt());
        if (found.isEmpty() && requestIsOver) {
            found = Optional.of(PaymentProviderResult.failed(null, NO_RECORD_CODE, NO_RECORD_MESSAGE));
        }
        found.filter(result -> requestIsOver || result.status() == PaymentProviderStatus.SUCCEEDED)
                .ifPresent(result -> paymentAttemptService.completeAttempt(payment.id(), result, null));
    }

    private void recoverRefund(UnknownProviderOutcome refund) {
        boolean requestIsOver = requestIsOver(refund);
        Optional<PaymentRefundProviderResult> found = paymentProviderRegistry
                .resolveExistingProvider(refund.providerCode())
                .findRefund(refund.id(), refund.providerPaymentId());
        if (found.isEmpty() && requestIsOver) {
            found = Optional.of(PaymentRefundProviderResult.failed(null, NO_RECORD_CODE, NO_RECORD_MESSAGE));
        }
        found.filter(result -> requestIsOver || result.status() == PaymentProviderStatus.SUCCEEDED)
                .ifPresent(result -> refundAttemptService.completeAttempt(refund.id(), result, null));
    }

    private boolean requestIsOver(UnknownProviderOutcome unknown) {
        return unknown.attemptedAt().isBefore(OffsetDateTime.now().minus(REQUEST_IS_OVER_AFTER));
    }
}
