package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.order.application.PaymentOrderPort;
import com.phu.ecommerceapi.order.application.PaymentOrderSnapshot;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.payment.application.PaymentRefundProviderResult;
import com.phu.ecommerceapi.payment.application.RefundAttemptPersistencePort;
import com.phu.ecommerceapi.payment.application.RefundAttemptSnapshot;
import com.phu.ecommerceapi.payment.application.RefundAttemptUpdate;
import com.phu.ecommerceapi.payment.application.RefundAttemptView;
import com.phu.ecommerceapi.payment.application.RefundWebhookAttempt;
import com.phu.ecommerceapi.payment.application.UnknownProviderOutcome;
import com.phu.ecommerceapi.payment.domain.PaymentForRefund;
import com.phu.ecommerceapi.payment.domain.RefundStatus;
import com.phu.ecommerceapi.shared.api.ConflictException;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
public class JpaRefundAttemptPersistenceAdapter implements RefundAttemptPersistencePort {

    private final PaymentOrderPort orders;
    private final PaymentRecordRepository paymentRepository;
    private final RefundRecordRepository refundRepository;

    public JpaRefundAttemptPersistenceAdapter(
            PaymentOrderPort orders,
            PaymentRecordRepository paymentRepository,
            RefundRecordRepository refundRepository
    ) {
        this.orders = orders;
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
    }

    @Override
    public Optional<PaymentForRefund> findPaymentForRefund(UUID paymentId) {
        return paymentRepository.findById(paymentId).map(this::paymentForRefund);
    }

    @Override
    public Optional<PaymentForRefund> lockPaymentForRefund(UUID paymentId) {
        return paymentRepository.lockById(paymentId).flatMap(this::findPaymentForRefund);
    }

    @Override
    public RefundAttemptSnapshot createRefund(
            UUID paymentId,
            String idempotencyKey,
            String providerIdempotencyKey,
            String reason
    ) {
        PaymentRecord payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        RefundRecord refund = RefundRecord.pending(payment, idempotencyKey, providerIdempotencyKey, reason);
        try {
            refund = refundRepository.saveAndFlush(refund);
        } catch (DataIntegrityViolationException exception) {
            throw new ConflictException("Payment already has a refund");
        }

        return new RefundAttemptSnapshot(
                refund.getId(),
                payment.getId(),
                payment.getOrderId(),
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

    private PaymentForRefund paymentForRefund(PaymentRecord payment) {
        String providerPaymentId = payment.getProviderPaymentId();
        return new PaymentForRefund(
                payment.getId(),
                payment.getCustomerId(),
                payment.getStatus(),
                orderStatus(payment),
                payment.getProviderCode(),
                providerPaymentId != null && !providerPaymentId.isBlank(),
                payment.getAmount(),
                Set.copyOf(refundRepository.findStatusesByPaymentId(payment.getId()))
        );
    }

    private OrderStatus orderStatus(PaymentRecord payment) {
        return orders.find(payment.getOrderId())
                .map(PaymentOrderSnapshot::status)
                .orElseThrow(() -> new IllegalStateException("Payment " + payment.getId() + " has no order"));
    }

    private String normalizeProviderCode(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("refund provider code is required");
        }
        return providerCode.trim().toLowerCase(Locale.ROOT);
    }
}
