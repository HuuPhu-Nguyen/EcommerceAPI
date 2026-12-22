package com.phu.ecommerceapi.payment.application;

import com.phu.ecommerceapi.audit.application.AuditEventCommand;
import com.phu.ecommerceapi.audit.application.AuditEventRecorder;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.ledger.application.PaymentLedgerPostingPort;
import com.phu.ecommerceapi.ledger.application.RefundLedgerPostingCommand;
import com.phu.ecommerceapi.order.application.OrderStockReleaseService;
import com.phu.ecommerceapi.order.application.PaymentOrderPort;
import com.phu.ecommerceapi.payment.domain.PaymentForRefund;
import com.phu.ecommerceapi.payment.domain.RefundRefusal;
import com.phu.ecommerceapi.shared.api.ConflictException;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import com.phu.ecommerceapi.shared.observability.BusinessMetrics;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class RefundAttemptService {

    private static final String REFUND_RESOURCE_TYPE = "REFUND";

    private final RefundAttemptPersistencePort refundAttempts;
    private final PaymentOrderPort orders;
    private final ProviderOutcomePersistenceService providerOutcomePersistenceService;
    private final PaymentLedgerPostingPort ledgerPostingPort;
    private final OrderStockReleaseService orderStockReleaseService;
    private final AuditEventRecorder auditEventRecorder;
    private final BusinessMetrics businessMetrics;

    public RefundAttemptService(
            RefundAttemptPersistencePort refundAttempts,
            PaymentOrderPort orders,
            ProviderOutcomePersistenceService providerOutcomePersistenceService,
            PaymentLedgerPostingPort ledgerPostingPort,
            OrderStockReleaseService orderStockReleaseService,
            AuditEventRecorder auditEventRecorder,
            BusinessMetrics businessMetrics
    ) {
        this.refundAttempts = refundAttempts;
        this.orders = orders;
        this.providerOutcomePersistenceService = providerOutcomePersistenceService;
        this.ledgerPostingPort = ledgerPostingPort;
        this.orderStockReleaseService = orderStockReleaseService;
        this.auditEventRecorder = auditEventRecorder;
        this.businessMetrics = businessMetrics;
    }

    @Transactional(readOnly = true)
    public RefundablePayment validateRefundable(long customerId, UUID paymentId) {
        PaymentForRefund payment = refundAttempts.findPaymentForRefund(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        assertMayRefund(payment, customerId);
        return new RefundablePayment(payment.paymentId(), payment.providerCode());
    }

    @Transactional
    public RefundAttemptSnapshot startAttempt(
            long customerId,
            UUID paymentId,
            String idempotencyKey,
            String reason
    ) {
        PaymentForRefund payment = refundAttempts.lockPaymentForRefund(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        assertMayRefund(payment, customerId);
        String providerIdempotencyKey = providerRefundIdempotencyKey(
                payment.providerCode(),
                customerId,
                paymentId,
                idempotencyKey
        );
        return refundAttempts.createRefund(paymentId, idempotencyKey, providerIdempotencyKey, reason);
    }

    private static void assertMayRefund(PaymentForRefund payment, long customerId) {
        payment.refusalFor(customerId).ifPresent(refusal -> {
            if (refusal == RefundRefusal.NOT_OWNER) {
                throw new AccessDeniedException(refusal.message());
            }
            throw new ConflictException(refusal.message());
        });
    }

    // The provider treats a repeated key as the same refund, so retrying with the same client key cannot refund twice.
    private static String providerRefundIdempotencyKey(
            String providerCode,
            long customerId,
            UUID paymentId,
            String idempotencyKey
    ) {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("payment provider code is required");
        }
        return "refund:%s:%d:%s:%s".formatted(
                providerCode.trim().toLowerCase(Locale.ROOT),
                customerId,
                paymentId,
                idempotencyKey.trim()
        );
    }

    @Transactional
    public RefundAttemptResponse completeAttempt(
            UUID refundId,
            PaymentRefundProviderResult providerResult,
            CurrentUser actor
    ) {
        RefundAttemptUpdate update;
        if (isSuccessful(providerResult)) {
            providerOutcomePersistenceService.recordProviderRefundSucceeded(refundId, providerResult);
            return finalizeProviderSucceededRefund(refundId, actor);
        } else if (providerResult.status() == PaymentProviderStatus.PENDING) {
            update = refundAttempts.markPending(refundId, providerResult);
            if (!update.transitioned()) {
                return toResponse(update.attempt());
            }
            recordAudit(actor, "REFUND_PENDING", update.attempt());
        } else {
            update = refundAttempts.markFailed(refundId, providerResult);
            if (!update.transitioned()) {
                return toResponse(update.attempt());
            }
            recordAudit(actor, "REFUND_FAILED", update.attempt());
        }

        businessMetrics.refundOutcome(update.attempt().providerCode(), update.attempt().status().name());
        return toResponse(update.attempt());
    }

    @Transactional
    public RefundAttemptResponse finalizeProviderSucceededRefund(UUID refundId, CurrentUser actor) {
        RefundAttemptUpdate update = refundAttempts.finalizeProviderSucceededRefund(refundId);
        if (!update.transitioned()) {
            return toResponse(update.attempt());
        }
        RefundAttemptView refund = update.attempt();
        orders.markRefunded(refund.orderId());
        ledgerPostingPort.postRefundSucceeded(new RefundLedgerPostingCommand(
                refund.refundId(),
                refund.paymentId(),
                refund.orderId(),
                refund.customerId(),
                refund.amount(),
                refund.currency(),
                refund.providerCode(),
                refund.providerRefundId()
        ));
        orderStockReleaseService.releaseStock(refund.orderId());
        recordAudit(actor, "REFUND_SUCCEEDED", refund);
        businessMetrics.refundOutcome(refund.providerCode(), refund.status().name());
        return toResponse(refund);
    }

    @Transactional
    public RefundAttemptResponse markProviderTimeout(UUID refundId, String message, CurrentUser actor) {
        RefundAttemptUpdate update = refundAttempts.markProviderTimeout(refundId, message);
        if (update.transitioned()) {
            recordAudit(actor, "REFUND_PROVIDER_TIMEOUT", update.attempt());
        }
        businessMetrics.refundOutcome(update.attempt().providerCode(), update.attempt().status().name());
        return toResponse(update.attempt());
    }

    @Transactional
    public void recordProviderUnavailable(
            CurrentUser actor,
            UUID paymentId,
            String providerCode,
            String message
    ) {
        auditEventRecorder.record(new AuditEventCommand(
                actor == null ? null : actor.subject(),
                "REFUND_PROVIDER_UNAVAILABLE",
                "PAYMENT",
                paymentId.toString(),
                "provider=%s; paymentId=%s; status=UNAVAILABLE; message=%s".formatted(
                        providerCode,
                        paymentId,
                        message
                )
        ));
        businessMetrics.refundOutcome(providerCode, "PROVIDER_UNAVAILABLE");
    }

    @Transactional(readOnly = true)
    public Optional<RefundAttemptResponse> findAttemptResponse(UUID refundId) {
        return refundAttempts.findAttempt(refundId)
                .map(this::toResponse);
    }

    private boolean isSuccessful(PaymentRefundProviderResult providerResult) {
        return providerResult.status() == PaymentProviderStatus.SUCCEEDED
                || providerResult.status() == PaymentProviderStatus.DUPLICATE;
    }

    private void recordAudit(CurrentUser actor, String action, RefundAttemptView refund) {
        auditEventRecorder.record(new AuditEventCommand(
                actor == null ? null : actor.subject(),
                action,
                REFUND_RESOURCE_TYPE,
                refund.refundId().toString(),
                "provider=%s; paymentId=%s; orderId=%s; status=%s; amount=%s %s".formatted(
                        refund.providerCode(),
                        refund.paymentId(),
                        refund.orderId(),
                        refund.status(),
                        refund.amount(),
                        refund.currency()
                )
        ));
    }

    private RefundAttemptResponse toResponse(RefundAttemptView refund) {
        return new RefundAttemptResponse(
                refund.refundId(),
                refund.paymentId(),
                refund.orderId(),
                refund.providerCode(),
                refund.status().name(),
                refund.providerStatus(),
                refund.providerRefundId(),
                refund.failureCode(),
                refund.providerMessage(),
                refund.amount(),
                refund.currency()
        );
    }
}
