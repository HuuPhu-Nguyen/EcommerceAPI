package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.order.application.PaymentOrderPort;
import com.phu.ecommerceapi.order.application.PaymentOrderSnapshot;
import com.phu.ecommerceapi.payment.application.PaymentAttemptPersistencePort;
import com.phu.ecommerceapi.payment.application.PaymentAttemptSnapshot;
import com.phu.ecommerceapi.payment.application.PaymentAttemptUpdate;
import com.phu.ecommerceapi.payment.application.PaymentAttemptView;
import com.phu.ecommerceapi.payment.application.PaymentProviderResult;
import com.phu.ecommerceapi.payment.application.PaymentWebhookAttempt;
import com.phu.ecommerceapi.payment.application.UnknownProviderOutcome;
import com.phu.ecommerceapi.payment.domain.OrderForPayment;
import com.phu.ecommerceapi.payment.domain.PaymentStatus;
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
public class JpaPaymentAttemptPersistenceAdapter implements PaymentAttemptPersistencePort {

    private final PaymentOrderPort orders;
    private final PaymentRecordRepository paymentRepository;

    public JpaPaymentAttemptPersistenceAdapter(
            PaymentOrderPort orders,
            PaymentRecordRepository paymentRepository
    ) {
        this.orders = orders;
        this.paymentRepository = paymentRepository;
    }

    @Override
    public Optional<OrderForPayment> findOrderForPayment(UUID orderId) {
        return orders.find(orderId).map(this::orderForPayment);
    }

    @Override
    public Optional<OrderForPayment> lockOrderForPayment(UUID orderId) {
        return orders.lock(orderId).map(this::orderForPayment);
    }

    @Override
    public PaymentAttemptSnapshot createAttempt(
            UUID orderId,
            String idempotencyKey,
            String providerCode,
            String providerIdempotencyKey
    ) {
        PaymentOrderSnapshot order = orders.find(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
        PaymentRecord payment = PaymentRecord.pending(order, idempotencyKey, providerCode, providerIdempotencyKey);
        try {
            payment = paymentRepository.saveAndFlush(payment);
        } catch (DataIntegrityViolationException exception) {
            throw new ConflictException("Order already has an active or successful payment attempt");
        }

        return new PaymentAttemptSnapshot(
                payment.getId(),
                order.id(),
                payment.getProviderCode(),
                payment.getProviderIdempotencyKey(),
                order.totalAmount(),
                order.currency()
        );
    }

    @Override
    public PaymentAttemptUpdate recordProviderSucceeded(UUID paymentId, PaymentProviderResult providerResult) {
        PaymentRecord payment = findForUpdate(paymentId);
        PaymentStatus previousStatus = payment.getStatus();
        payment.recordProviderSucceeded(providerResult);
        return new PaymentAttemptUpdate(toView(payment), payment.getStatus() != previousStatus);
    }

    @Override
    public PaymentAttemptUpdate finalizeProviderSucceededPayment(UUID paymentId) {
        PaymentRecord payment = findForUpdate(paymentId);
        PaymentStatus previousStatus = payment.getStatus();
        payment.finalizeProviderSucceeded();
        return new PaymentAttemptUpdate(toView(payment), payment.getStatus() != previousStatus);
    }

    @Override
    public PaymentAttemptUpdate markFailed(UUID paymentId, PaymentProviderResult providerResult) {
        PaymentRecord payment = findForUpdate(paymentId);
        PaymentStatus previousStatus = payment.getStatus();
        payment.markFailed(providerResult);
        return new PaymentAttemptUpdate(toView(payment), payment.getStatus() != previousStatus);
    }

    @Override
    public PaymentAttemptUpdate markPending(UUID paymentId, PaymentProviderResult providerResult) {
        PaymentRecord payment = findForUpdate(paymentId);
        boolean updated = payment.markPending(providerResult);
        return new PaymentAttemptUpdate(toView(payment), updated);
    }

    @Override
    public PaymentAttemptUpdate markProviderTimeout(UUID paymentId, String message) {
        PaymentRecord payment = findForUpdate(paymentId);
        if (payment.getStatus().isTerminal()) {
            return new PaymentAttemptUpdate(toView(payment), false);
        }
        payment.markProviderTimeout(message);
        return new PaymentAttemptUpdate(toView(payment), true);
    }

    @Override
    public Optional<PaymentAttemptView> findAttempt(UUID paymentId) {
        return paymentRepository.findById(paymentId)
                .map(this::toView);
    }

    @Override
    public Optional<PaymentWebhookAttempt> findForProviderWebhook(
            String providerCode,
            UUID paymentId,
            String providerPaymentId
    ) {
        String normalizedProviderCode = normalizeProviderCode(providerCode);
        if (paymentId != null) {
            return paymentRepository.findWebhookAttemptByIdAndProvider(
                    paymentId,
                    normalizedProviderCode,
                    providerPaymentId
            );
        }
        if (providerPaymentId != null) {
            return paymentRepository.findWebhookAttemptByProviderReference(
                    normalizedProviderCode,
                    providerPaymentId
            );
        }
        return Optional.empty();
    }

    @Override
    public List<UnknownProviderOutcome> findUnknownOutcomes(int limit) {
        return paymentRepository.findUnknownOutcomes(PageRequest.of(0, limit));
    }

    private PaymentRecord findForUpdate(UUID paymentId) {
        paymentRepository.lockById(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
        return paymentRepository.findById(paymentId)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
    }

    private PaymentAttemptView toView(PaymentRecord payment) {
        return new PaymentAttemptView(
                payment.getId(),
                payment.getOrderId(),
                payment.getCustomerId(),
                payment.getProviderCode(),
                payment.getProviderIdempotencyKey(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getStatus(),
                payment.getProviderStatus(),
                payment.getProviderPaymentId(),
                payment.getFailureCode(),
                payment.getProviderMessage()
        );
    }

    private OrderForPayment orderForPayment(PaymentOrderSnapshot order) {
        return new OrderForPayment(
                order.id(),
                order.customerId(),
                order.status(),
                order.totalAmount(),
                order.currency(),
                Set.copyOf(paymentRepository.findStatusesByOrderId(order.id()))
        );
    }

    private String normalizeProviderCode(String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            throw new IllegalArgumentException("payment provider code is required");
        }
        return providerCode.trim().toLowerCase(Locale.ROOT);
    }
}
