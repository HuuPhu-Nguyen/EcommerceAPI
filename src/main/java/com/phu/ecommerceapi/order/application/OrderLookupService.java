package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.customer.application.CustomerProfileLookup;
import com.phu.ecommerceapi.identity.application.CurrentUser;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import com.phu.ecommerceapi.shared.api.PageResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class OrderLookupService {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    private final OrderPersistencePort orders;
    private final CustomerProfileLookup customerProfileLookup;

    public OrderLookupService(OrderPersistencePort orders, CustomerProfileLookup customerProfileLookup) {
        this.orders = orders;
        this.customerProfileLookup = customerProfileLookup;
    }

    @Transactional(readOnly = true)
    public PageResponse<OrderSummaryResponse> listOrders(CurrentUser currentUser, int page, int size) {
        long customerId = customerProfileLookup.requireCustomerId(currentUser);
        return orders.findCustomerOrders(customerId, Math.max(page, 0), normalizePageSize(size));
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID orderId, CurrentUser currentUser) {
        long customerId = customerProfileLookup.requireCustomerId(currentUser);
        OrderResponse order = orders.findOrder(orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
        if (order.customerId() != customerId) {
            throw new AccessDeniedException("Order does not belong to current user");
        }
        return order;
    }

    private static int normalizePageSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
