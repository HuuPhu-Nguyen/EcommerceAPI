package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.payment.application.PaymentRefundProviderResult;
import com.phu.ecommerceapi.payment.application.RefundAttemptPersistencePort;
import com.phu.ecommerceapi.payment.application.RefundAttemptSnapshot;
import com.phu.ecommerceapi.payment.application.RefundAttemptUpdate;
import com.phu.ecommerceapi.payment.application.RefundAttemptView;
import com.phu.ecommerceapi.payment.application.RefundWebhookAttempt;
import com.phu.ecommerceapi.payment.application.RefundablePayment;
import com.phu.ecommerceapi.payment.application.UnknownProviderOutcome;
import com.phu.ecommerceapi.payment.domain.PaymentStatus;
import com.phu.ecommerceapi.payment.domain.RefundStatus;
import com.phu.ecommerceapi.shared.api.ConflictException;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Component
public class JpaRefundAttemptPersistenceAdapter implements RefundAttemptPersistencePort {

    private final PaymentRecordRepository paymentRepository;
    private final RefundRecordRepository refundRepository;

    public JpaRefundAttemptPersistenceAdapter(
            PaymentRecordRepository paymentRepository,
            RefundRecordRepository refundRepository
    ) {
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
    }

    @Override
    public RefundablePayment validateRefundable(long customerId, UUID paymentId) {
        PaymentRecord payment = paymentRepository.findWithOrderById(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        assertRefundable(payment, customerId);
        return new RefundablePayment(payment.getId(), payment.getProviderCode());
    }

    @Override
    public RefundAttemptSnapshot startAttempt(
            long customerId,
            UUID paymentId,
            String idempotencyKey,
            String reason
    ) {
        paymentRepository.lockById(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        PaymentRecord payment = paymentRepository.findWithOrderById(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        assertRefundable(payment, customerId);

        String providerIdempotencyKey = providerRefundIdempotencyKey(
                payment.getProviderCode(),
                customerId,
                paymentId,
                idempotencyKey
        );
        RefundRecord refund = RefundRecord.pending(payment, idempotencyKey, providerIdempotencyKey, reason);
        try {
            refund = refundRepository.saveAndFlush(refund);
        } catch (DataIntegrityViolationException exception) {
            throw new ConflictException("Payment already has a refund");
        }

        return new RefundAttemptSnapshot(
                refund.getId(),
                payment.getId(),
                payment.getOrder().getId(),
                refund.getProviderCode(),
                refund.getProviderIdempotencyKey(),
                payment.getProviderPaymentId(),
                payment.getAmount(),
                payment.getCurrency()
        );
    }

    @Override
    public RefundAttemptUpdate recordProviderRefundSucceeded(UUID refundId, PaymentRefundProviderResult providerResult) {
        RefundRecord refund = findForUpdate(refundId);
        RefundStatus previousStatus = refund.getStatus();
        refund.recordProviderSucceeded(providerResult);
        return new RefundAttemptUpdate(toView(refund), refund.getStatus() != previousStatus);
    }

    @Override
    public RefundAttemptUpdate finalizeProviderSucceededRefund(UUID refundId) {
        RefundRecord refund = findForUpdate(refundId);
        RefundStatus previousStatus = refund.getStatus();
        refund.finalizeProviderSucceeded();
        boolean transitioned = refund.getStatus() != previousStatus;
        if (transitioned) {
            refund.getPayment().markRefunded();
            refund.getPayment().getOrder().refund();
        }
        return new RefundAttemptUpdate(toView(refund), transitioned);
    }

    @Override
    public RefundAttemptUpdate markFailed(UUID refundId, PaymentRefundProviderResult providerResult) {
        RefundRecord refund = findForUpdate(refundId);
        RefundStatus previousStatus = refund.getStatus();
        refund.markFailed(providerResult);
        return new RefundAttemptUpdate(toView(refund), refund.getStatus() != previousStatus);
    }

    @Override
    public RefundAttemptUpdate markPending(UUID refundId, PaymentRefundProviderResult providerResult) {
        RefundRecord refund = findForUpdate(refundId);
        boolean updated = refund.markPending(providerResult);
        return new RefundAttemptUpdate(toView(refund), updated);
    }

    @Override
    public RefundAttemptUpdate markProviderTimeout(UUID refundId, String message) {
        RefundRecord refund = findForUpdate(refundId);
        if (refund.getStatus().isTerminal()) {
            return new RefundAttemptUpdate(toView(refund), false);
        }
        refund.markProviderTimeout(message);
        return new RefundAttemptUpdate(toView(refund), true);
    }

    @Override
    public Optional<RefundAttemptView> findAttempt(UUID refundId) {
        return refundRepository.findWithPaymentById(refundId)
                .map(this::toView);
    }

    @Override
    public Optional<RefundWebhookAttempt> findForProviderWebhook(
            String providerCode,
            UUID refundId,
            String providerRefundId
    ) {
        String normalizedProviderCode = normalizeProviderCode(providerCode);
        if (refundId != null) {
            return refundRepository.findWebhookAttemptByIdAndProvider(
                    refundId,
                    normalizedProviderCode,
                    providerRefundId
            );
        }
        if (providerRefundId != null) {
            return refundRepository.findWebhookAttemptByProviderReference(
                    normalizedProviderCode,
                    providerRefundId
            );
        }
        return Optional.empty();
    }

    @Override
    public List<UnknownProviderOutcome> findUnknownOutcomes(int limit) {
        return refundRepository.findUnknownOutcomes(PageRequest.of(0, limit));
    }

    private RefundRecord findForUpdate(UUID refundId) {
        refundRepository.lockById(refundId)
                .orElseThrow(() -> new NotFoundException("Refund not found"));
        return refundRepository.findWithPaymentById(refundId)
                .orElseThrow(() -> new NotFoundException("Refund not found"));
    }

    private void assertRefundable(PaymentRecord payment, long customerId) {
        if (payment.getCustomerId() != customerId) {
            throw new AccessDeniedException("Payment does not belong to current user");
        }
        if (payment.getStatus() != PaymentStatus.SUCCEEDED) {
            throw new ConflictException("Payment is not refundable");
        }
        if (payment.getOrder().getStatus() != OrderStatus.PAID) {
            throw new ConflictException("Order is not refundable");
        }
        if (payment.getProviderPaymentId() == null || payment.getProviderPaymentId().isBlank()) {
            throw new ConflictException("Payment is missing provider confirmation");
        }
        if (payment.getAmount() == null || payment.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new ConflictException("Refund amount must be positive");
        }
        // A failed refund moved no money, so it does not block a retry; any other refund does.
        if (refundRepository.existsByPaymentIdAndStatusNot(payment.getId(), RefundStatus.FAILED)) {
            throw new ConflictException("Payment already has a refund");
        }
    }

    private RefundAttemptView toView(RefundRecord refund) {
        return new RefundAttemptView(
                refund.getId(),
                refund.getPayment().getId(),
                refund.getOrderId(),
                refund.getCustomerId(),
                refund.getProviderCode(),
                refund.getProviderIdempotencyKey(),
                refund.getAmount(),
                refund.getCurrency(),
                refund.getStatus(),
                refund.getProviderStatus(),
                refund.getProviderRefundId(),
                refund.getFailureCode(),
                refund.getProviderMessage()
        );
    }

    private String providerRefundIdempotencyKey(
            String providerCode,
            long customerId,
            UUID paymentId,
            String idempotencyKey
    ) {
        return "refund:%s:%d:%s:%s".formatted(
                normalizeProviderCode(providerCode),
                customerId,
                paymentId,
                idempotencyKey.trim()
        );
    }

    private String normalizeProviderCode(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("refund provider code is required");
        }
        return providerCode.trim().toLowerCase(Locale.ROOT);
    }
}
