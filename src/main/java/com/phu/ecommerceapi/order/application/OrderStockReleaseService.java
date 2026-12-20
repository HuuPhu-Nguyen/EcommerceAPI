package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.inventory.application.InventoryReservationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.UUID;

@Service
public class OrderStockReleaseService {

    private final OrderPersistencePort orderPersistencePort;
    private final InventoryReservationService inventoryReservationService;

    public OrderStockReleaseService(
            OrderPersistencePort orderPersistencePort,
            InventoryReservationService inventoryReservationService
    ) {
        this.orderPersistencePort = orderPersistencePort;
        this.inventoryReservationService = inventoryReservationService;
    }

    /**
     * Returns an order's stock. Must run in the transaction that cancels or refunds the order, so the
     * stock is returned exactly once, and before that transaction writes its audit event: checkout
     * locks stock first and the audit chain second, and the opposite order could deadlock with it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseStock(UUID orderId) {
        orderPersistencePort.findReservedItems(orderId)
                .stream()
                .sorted(Comparator.comparingLong(ReservedOrderItem::productId))
                .forEach(item -> inventoryReservationService.release(item.productId(), item.quantity()));
    }
}
