package com.phu.ecommerceapi.payment.application;

import com.phu.ecommerceapi.audit.application.AuditEventCommand;
import com.phu.ecommerceapi.audit.application.AuditEventRecorder;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.ledger.application.PaymentLedgerPostingCommand;
import com.phu.ecommerceapi.ledger.application.PaymentLedgerPostingPort;
import com.phu.ecommerceapi.order.application.PaymentOrderPort;
import com.phu.ecommerceapi.payment.domain.OrderForPayment;
import com.phu.ecommerceapi.payment.domain.PaymentRefusal;
import com.phu.ecommerceapi.shared.api.ConflictException;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import com.phu.ecommerceapi.shared.observability.BusinessMetrics;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentAttemptService {

    private static final String PAYMENT_RESOURCE_TYPE = "PAYMENT";

    private final PaymentAttemptPersistencePort paymentAttempts;
    private final PaymentOrderPort orders;
    private final ProviderOutcomePersistenceService providerOutcomePersistenceService;
    private final PaymentLedgerPostingPort ledgerPostingPort;
    private final AuditEventRecorder auditEventRecorder;
    private final BusinessMetrics businessMetrics;

    public PaymentAttemptService(
            PaymentAttemptPersistencePort paymentAttempts,
            PaymentOrderPort orders,
            ProviderOutcomePersistenceService providerOutcomePersistenceService,
            PaymentLedgerPostingPort ledgerPostingPort,
            AuditEventRecorder auditEventRecorder,
            BusinessMetrics businessMetrics
    ) {
        this.paymentAttempts = paymentAttempts;
        this.orders = orders;
        this.providerOutcomePersistenceService = providerOutcomePersistenceService;
        this.ledgerPostingPort = ledgerPostingPort;
        this.auditEventRecorder = auditEventRecorder;
        this.businessMetrics = businessMetrics;
    }

    @Transactional(readOnly = true)
    public PaymentPayableOrder validatePayable(long customerId, UUID orderId, String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("payment provider code is required");
        }
        OrderForPayment order = paymentAttempts.findOrderForPayment(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
        assertMayPay(order, customerId);
        return new PaymentPayableOrder(order.orderId(), order.total(), order.currency());
    }

    @Transactional
    public PaymentAttemptSnapshot startAttempt(
            long customerId,
            UUID orderId,
            String idempotencyKey,
            String providerCode,
            String providerIdempotencyKey
    ) {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("payment provider code is required");
        }
        if (providerIdempotencyKey == null || providerIdempotencyKey.isBlank()) {
            throw new IllegalArgumentException("payment provider idempotency key is required");
        }
        OrderForPayment order = paymentAttempts.lockOrderForPayment(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
        assertMayPay(order, customerId);
        return paymentAttempts.createAttempt(orderId, idempotencyKey, providerCode, providerIdempotencyKey);
    }

    private static void assertMayPay(OrderForPayment order, long customerId) {
        order.refusalFor(customerId).ifPresent(refusal -> {
            if (refusal == PaymentRefusal.NOT_OWNER) {
                throw new AccessDeniedException(refusal.message());
            }
            throw new ConflictException(refusal.message());
        });
    }

    @Transactional
    public PaymentAttemptResponse completeAttempt(
            UUID paymentId,
            PaymentProviderResult providerResult,
            CurrentUser actor
    ) {
        PaymentAttemptUpdate update;
        if (isSuccessful(providerResult)) {
            providerOutcomePersistenceService.recordProviderSucceeded(paymentId, providerResult);
            return finalizeProviderSucceededPayment(paymentId, actor);
        } else if (providerResult.status() == PaymentProviderStatus.PENDING) {
            update = paymentAttempts.markPending(paymentId, providerResult);
            if (!update.transitioned()) {
                return PaymentAttemptResponse.from(update.attempt());
            }
            recordAudit(actor, "PAYMENT_PENDING", update.attempt());
        } else {
            update = paymentAttempts.markFailed(paymentId, providerResult);
            if (!update.transitioned()) {
                return PaymentAttemptResponse.from(update.attempt());
            }
            recordAudit(actor, "PAYMENT_FAILED", update.attempt());
        }

        businessMetrics.paymentOutcome(update.attempt().providerCode(), update.attempt().status().name());
        return PaymentAttemptResponse.from(update.attempt());
    }

    @Transactional
    public PaymentAttemptResponse finalizeProviderSucceededPayment(UUID paymentId, CurrentUser actor) {
        PaymentAttemptUpdate update = paymentAttempts.finalizeProviderSucceededPayment(paymentId);
        if (!update.transitioned()) {
            return PaymentAttemptResponse.from(update.attempt());
        }
        PaymentAttemptView payment = update.attempt();
        orders.markPaid(payment.orderId());
        ledgerPostingPort.postPaymentSucceeded(new PaymentLedgerPostingCommand(
                payment.paymentId(),
                payment.orderId(),
                payment.customerId(),
                payment.amount(),
                payment.currency(),
                payment.providerPaymentId()
        ));
        recordAudit(actor, "PAYMENT_SUCCEEDED", payment);
        businessMetrics.paymentOutcome(payment.providerCode(), payment.status().name());
        return PaymentAttemptResponse.from(payment);
    }

    @Transactional
    public PaymentAttemptResponse markProviderTimeout(UUID paymentId, String message, CurrentUser actor) {
        PaymentAttemptUpdate update = paymentAttempts.markProviderTimeout(paymentId, message);
        if (update.transitioned()) {
            recordAudit(actor, "PAYMENT_PROVIDER_TIMEOUT", update.attempt());
        }
        businessMetrics.paymentOutcome(update.attempt().providerCode(), update.attempt().status().name());
        return PaymentAttemptResponse.from(update.attempt());
    }

    @Transactional(readOnly = true)
    public Optional<PaymentAttemptResponse> findAttemptResponse(UUID paymentId) {
        return paymentAttempts.findAttempt(paymentId)
                .map(PaymentAttemptResponse::from);
    }

    private boolean isSuccessful(PaymentProviderResult providerResult) {
        return providerResult.status() == PaymentProviderStatus.SUCCEEDED
                || providerResult.status() == PaymentProviderStatus.DUPLICATE;
    }

    private void recordAudit(CurrentUser actor, String action, PaymentAttemptView payment) {
        auditEventRecorder.record(new AuditEventCommand(
                actor == null ? null : actor.subject(),
                action,
                PAYMENT_RESOURCE_TYPE,
                payment.paymentId().toString(),
                "provider=%s; orderId=%s; status=%s; amount=%s %s".formatted(
                        payment.providerCode(),
                        payment.orderId(),
                        payment.status(),
                        payment.amount(),
                        payment.currency()
                )
        ));
    }
}
