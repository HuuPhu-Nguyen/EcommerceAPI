package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.order.application.OrderPaymentStatusPort;
import com.phu.ecommerceapi.payment.domain.PaymentStatus;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Component
public class JpaOrderPaymentStatusAdapter implements OrderPaymentStatusPort {

    private final PaymentRecordRepository paymentRepository;

    public JpaOrderPaymentStatusAdapter(PaymentRecordRepository paymentRepository) {
        this.paymentRepository = paymentRepository;
    }

    @Override
    public List<UUID> findUnpaidOrderIds(OffsetDateTime createdBefore, int limit) {
        return paymentRepository.findUnpaidOrderIds(createdBefore, PageRequest.of(0, limit));
    }

    @Override
    public boolean hasOpenOrSuccessfulPayment(UUID orderId) {
        return paymentRepository.existsByOrderIdAndStatusNot(orderId, PaymentStatus.FAILED);
    }
}
