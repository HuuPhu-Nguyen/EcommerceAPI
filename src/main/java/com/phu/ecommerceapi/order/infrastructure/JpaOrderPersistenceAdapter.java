package com.phu.ecommerceapi.order.infrastructure;

import com.phu.ecommerceapi.order.application.OrderItemResponse;
import com.phu.ecommerceapi.order.application.OrderPersistencePort;
import com.phu.ecommerceapi.order.application.OrderResponse;
import com.phu.ecommerceapi.order.application.OrderSummaryResponse;
import com.phu.ecommerceapi.order.application.ReservedOrderItem;
import com.phu.ecommerceapi.order.domain.OrderStatus;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import com.phu.ecommerceapi.shared.api.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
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

    @Override
    public Optional<OrderResponse> findOrder(UUID orderId) {
        return orderRepository.findWithItemsById(orderId).map(JpaOrderPersistenceAdapter::toResponse);
    }

    @Override
    public PageResponse<OrderSummaryResponse> findCustomerOrders(long customerId, int page, int size) {
        Page<OrderSummaryResponse> orders = orderRepository.findSummariesByCustomerId(
                customerId,
                PageRequest.of(page, size)
        );
        return new PageResponse<>(
                orders.getContent(),
                orders.getNumber(),
                orders.getSize(),
                orders.getTotalElements(),
                orders.getTotalPages()
        );
    }

    private static OrderResponse toResponse(CustomerOrderRecord order) {
        List<OrderItemResponse> items = order.getItems()
                .stream()
                .sorted(Comparator.comparingLong(OrderItemRecord::getProductId))
                .map(item -> new OrderItemResponse(
                        item.getProductId(),
                        item.getProductName(),
                        item.getQuantity(),
                        item.getUnitPriceAmount(),
                        order.getCurrency(),
                        item.getLineTotalAmount()
                ))
                .toList();

        return new OrderResponse(
                order.getId(),
                order.getCartId(),
                order.getCustomerId(),
                order.getStatus(),
                order.getTotalAmount(),
                order.getCurrency(),
                order.getCreatedAt(),
                items
        );
    }
}
