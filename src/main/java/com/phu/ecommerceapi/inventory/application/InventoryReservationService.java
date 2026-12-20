package com.phu.ecommerceapi.inventory.application;

import com.phu.ecommerceapi.outbox.application.OutboxEventRecorder;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import com.phu.ecommerceapi.shared.api.OutOfStockException;
import com.phu.ecommerceapi.shared.domain.Quantity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InventoryReservationService {

    private static final Logger LOGGER = LoggerFactory.getLogger(InventoryReservationService.class);
    private static final String STOCK_CHANGED_EVENT_TYPE = "StockChanged";
    private static final String PRODUCT_AGGREGATE_TYPE = "PRODUCT";

    private final InventoryPersistencePort inventoryPersistencePort;
    private final OutboxEventRecorder outboxEventRecorder;

    public InventoryReservationService(
            InventoryPersistencePort inventoryPersistencePort,
            OutboxEventRecorder outboxEventRecorder
    ) {
        this.inventoryPersistencePort = inventoryPersistencePort;
        this.outboxEventRecorder = outboxEventRecorder;
    }

    @Transactional
    public InventorySnapshot initializeInventory(long productId, int availableQuantity) {
        InventoryState inventory = inventoryPersistencePort.initialize(productId, availableQuantity);
        recordStockChanged(inventory, "INITIALIZED");
        return toSnapshot(inventory);
    }

    @Transactional
    public InventorySnapshot setAvailableQuantity(long productId, int availableQuantity) {
        if (availableQuantity < 0) {
            throw new IllegalArgumentException("Available quantity cannot be negative");
        }
        InventoryState inventory = inventoryPersistencePort.setAvailableQuantity(productId, availableQuantity);
        recordStockChanged(inventory, "AVAILABLE_QUANTITY_SET");
        return toSnapshot(inventory);
    }

    @Transactional
    public void reserve(long productId, int requestedQuantity) {
        Quantity quantity = Quantity.of(requestedQuantity);
        boolean reserved = inventoryPersistencePort.reserve(productId, quantity.value());
        if (!reserved) {
            throw new OutOfStockException("Not enough stock is available");
        }
        recordStockChanged(inventory(productId), "RESERVED");
    }

    /**
     * Returns reserved units to available stock. If fewer are reserved than requested, it returns
     * what is there and logs the gap: a miscount must not block a refund or cancellation.
     */
    @Transactional
    public void release(long productId, int requestedQuantity) {
        Quantity quantity = Quantity.of(requestedQuantity);
        int released = inventoryPersistencePort.release(productId, quantity.value());
        if (released < quantity.value()) {
            LOGGER.warn(
                    "Returned only {} of {} units to stock for product {}: no more were reserved",
                    released,
                    quantity.value(),
                    productId
            );
        }
        if (released > 0) {
            recordStockChanged(inventory(productId), "RELEASED");
        }
    }

    @Transactional(readOnly = true)
    public InventorySnapshot getInventory(long productId) {
        InventoryState inventory = inventory(productId);
        return new InventorySnapshot(
                inventory.productId(),
                inventory.availableQuantity(),
                inventory.reservedQuantity()
        );
    }

    private InventoryState inventory(long productId) {
        return inventoryPersistencePort.findByProductId(productId)
                .orElseThrow(() -> new NotFoundException("Inventory not found"));
    }

    private InventorySnapshot toSnapshot(InventoryState inventory) {
        return new InventorySnapshot(
                inventory.productId(),
                inventory.availableQuantity(),
                inventory.reservedQuantity()
        );
    }

    private void recordStockChanged(InventoryState inventory, String reason) {
        outboxEventRecorder.record(
                PRODUCT_AGGREGATE_TYPE,
                Long.toString(inventory.productId()),
                STOCK_CHANGED_EVENT_TYPE,
                new StockChangedEventPayload(
                        inventory.productId(),
                        inventory.availableQuantity(),
                        inventory.reservedQuantity(),
                        reason
                )
        );
    }
}
