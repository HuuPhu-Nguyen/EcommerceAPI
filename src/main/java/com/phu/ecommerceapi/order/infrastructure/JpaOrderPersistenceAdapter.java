package com.phu.ecommerceapi.order.infrastructure;

import com.phu.ecommerceapi.order.application.OrderPersistencePort;
import com.phu.ecommerceapi.order.application.ReservedOrderItem;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class JpaOrderPersistenceAdapter implements OrderPersistencePort {

    private final CustomerOrderRepository orderRepository;

    public JpaOrderPersistenceAdapter(CustomerOrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Override
    public boolean lockIfAwaitingPayment(UUID orderId) {
        return orderRepository.lockById(orderId)
                .flatMap(orderRepository::findById)
                .filter(order -> order.getStatus() == OrderStatus.PENDING_PAYMENT)
                .isPresent();
    }

    @Override
    public void cancel(UUID orderId) {
        orderRepository.findById(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"))
                .cancel();
    }

    @Override
    public List<ReservedOrderItem> findReservedItems(UUID orderId) {
        return orderRepository.findReservedItems(orderId);
    }
}
