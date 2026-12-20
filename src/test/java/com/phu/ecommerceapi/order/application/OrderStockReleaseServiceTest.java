package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.inventory.application.InventoryReservationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderStockReleaseServiceTest {

    @Mock
    private OrderPersistencePort orderPersistencePort;

    @Mock
    private InventoryReservationService inventoryReservationService;

    @Test
    void releasesEveryItemInProductOrder() {
        UUID orderId = UUID.randomUUID();
        when(orderPersistencePort.findReservedItems(orderId)).thenReturn(List.of(
                new ReservedOrderItem(300L, 1),
                new ReservedOrderItem(100L, 2),
                new ReservedOrderItem(200L, 3)
        ));

        new OrderStockReleaseService(orderPersistencePort, inventoryReservationService).releaseStock(orderId);

        InOrder releases = inOrder(inventoryReservationService);
        releases.verify(inventoryReservationService).release(100L, 2);
        releases.verify(inventoryReservationService).release(200L, 3);
        releases.verify(inventoryReservationService).release(300L, 1);
    }
}
