package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.order.application.PaymentOrderSnapshot;
import com.phu.ecommerceapi.payment.application.PaymentProviderResult;
import com.phu.ecommerceapi.payment.domain.PaymentStateMachine;
import com.phu.ecommerceapi.payment.domain.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "payment_record")
public class PaymentRecord {

    @Id
    @Column(columnDefinition = "uuid")
    private UUID id;

    @Column(nullable = false, columnDefinition = "uuid")
    private UUID orderId;

    @Column(nullable = false)
    private long customerId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private PaymentStatus status;

    @Column(nullable = false, length = 50)
    private String providerCode;

    @Column(nullable = false, length = 255)
    private String providerIdempotencyKey;

    private String providerPaymentId;

    @Column(length = 40)
    private String providerStatus;

    @Column(length = 100)
    private String failureCode;

    @Column(length = 500)
    private String providerMessage;

    @Column(nullable = false, length = 128)
    private String idempotencyKey;

    @Column(nullable = false)
    private OffsetDateTime createdAt;

    private OffsetDateTime completedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected PaymentRecord() {
    }

    private PaymentRecord(
            PaymentOrderSnapshot order,
            String idempotencyKey,
            String providerCode,
            String providerIdempotencyKey
    ) {
        this.id = UUID.randomUUID();
        this.orderId = Objects.requireNonNull(order, "payment order is required").id();
        this.customerId = order.customerId();
        this.amount = Objects.requireNonNull(order.totalAmount(), "payment amount is required");
        this.currency = Objects.requireNonNull(order.currency(), "payment currency is required");
        this.status = PaymentStatus.PENDING;
        this.providerCode = normalizeProviderCode(providerCode);
        this.providerIdempotencyKey = requireText(providerIdempotencyKey, "provider idempotency key");
        this.idempotencyKey = requireText(idempotencyKey, "idempotency key");
        this.createdAt = OffsetDateTime.now();
    }

    public static PaymentRecord pending(
            PaymentOrderSnapshot order,
            String idempotencyKey,
            String providerCode,
            String providerIdempotencyKey
    ) {
        return new PaymentRecord(order, idempotencyKey, providerCode, providerIdempotencyKey);
    }

    public void recordProviderSucceeded(PaymentProviderResult providerResult) {
        PaymentStatus nextStatus = PaymentStateMachine.providerSucceeded(status);
        if (nextStatus == status) {
            return;
        }
        this.status = nextStatus;
        this.providerPaymentId = requireText(providerResult.providerPaymentId(), "provider payment id");
        this.providerStatus = requireText(providerResult.providerStatus(), "provider status");
        this.failureCode = null;
        this.providerMessage = providerResult.message();
        this.completedAt = null;
    }

    public void finalizeProviderSucceeded() {
        PaymentStatus nextStatus = PaymentStateMachine.finalizeProviderSucceeded(status);
        if (nextStatus == status) {
            return;
        }
        if (providerPaymentId == null || providerPaymentId.isBlank()) {
            throw new IllegalStateException("Provider payment id is required before finalizing payment");
        }
        this.status = nextStatus;
        this.completedAt = OffsetDateTime.now();
    }

    public void markFailed(PaymentProviderResult providerResult) {
        PaymentStatus nextStatus = PaymentStateMachine.providerFailed(status);
        if (nextStatus == status) {
            return;
        }
        this.status = nextStatus;
        if (providerResult.providerPaymentId() != null) {
            this.providerPaymentId = providerResult.providerPaymentId();
        }
        this.providerStatus = requireText(providerResult.providerStatus(), "provider status");
        this.failureCode = requireText(providerResult.failureCode(), "provider failure code");
        this.providerMessage = providerResult.message();
        this.completedAt = OffsetDateTime.now();
    }

    public boolean markPending(PaymentProviderResult providerResult) {
        if (!status.awaitsProvider()) {
            return false;
        }
        this.status = PaymentStatus.PENDING;
        this.providerPaymentId = requireText(providerResult.providerPaymentId(), "provider payment id");
        this.providerStatus = requireText(providerResult.providerStatus(), "provider status");
        this.failureCode = null;
        this.providerMessage = providerResult.message();
        this.completedAt = null;
        return true;
    }

    public void markProviderTimeout(String message) {
        PaymentStatus nextStatus = PaymentStateMachine.providerTimedOut(status);
        if (nextStatus == status) {
            return;
        }
        this.status = nextStatus;
        this.providerStatus = "TIMEOUT";
        this.failureCode = "provider_timeout";
        this.providerMessage = message;
        this.completedAt = OffsetDateTime.now();
    }

    public void markRefunded() {
        PaymentStatus nextStatus = PaymentStateMachine.refund(status);
        if (nextStatus == status) {
            return;
        }
        this.status = nextStatus;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public long getCustomerId() {
        return customerId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getProviderCode() {
        return providerCode;
    }

    public String getProviderIdempotencyKey() {
        return providerIdempotencyKey;
    }

    public String getProviderPaymentId() {
        return providerPaymentId;
    }

    public String getProviderStatus() {
        return providerStatus;
    }

    public String getFailureCode() {
        return failureCode;
    }

    public String getProviderMessage() {
        return providerMessage;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getCompletedAt() {
        return completedAt;
    }

    public long getVersion() {
        return version;
    }

    private String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " is required");
        }
        return value.trim();
    }

    private String normalizeProviderCode(String value) {
        return requireText(value, "provider code").toLowerCase(Locale.ROOT);
    }
}
