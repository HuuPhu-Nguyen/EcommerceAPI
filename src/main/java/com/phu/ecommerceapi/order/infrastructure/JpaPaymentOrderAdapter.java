package com.phu.ecommerceapi.order.infrastructure;

import com.phu.ecommerceapi.order.application.PaymentOrderPort;
import com.phu.ecommerceapi.order.application.PaymentOrderSnapshot;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Component
@Transactional(propagation = Propagation.MANDATORY)
public class JpaPaymentOrderAdapter implements PaymentOrderPort {

    private final CustomerOrderRepository orderRepository;

    public JpaPaymentOrderAdapter(CustomerOrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Override
    public Optional<PaymentOrderSnapshot> find(UUID orderId) {
        return orderRepository.findById(orderId).map(JpaPaymentOrderAdapter::toSnapshot);
    }

    @Override
    public Optional<PaymentOrderSnapshot> lock(UUID orderId) {
        return orderRepository.lockById(orderId).flatMap(this::find);
    }

    @Override
    public void markPaid(UUID orderId) {
        load(orderId).markPaid();
    }

    @Override
    public void markRefunded(UUID orderId) {
        load(orderId).refund();
    }

    private CustomerOrderRecord load(UUID orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
    }

    private static PaymentOrderSnapshot toSnapshot(CustomerOrderRecord order) {
        return new PaymentOrderSnapshot(
                order.getId(),
                order.getCustomerId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getCurrency()
        );
    }
}
