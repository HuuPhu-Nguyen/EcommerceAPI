package com.phu.ecommerceapi.inventory.application;

import java.util.Optional;

public interface InventoryPersistencePort {

    InventorySnapshot initialize(long productId, int availableQuantity);

    InventorySnapshot setAvailableQuantity(long productId, int availableQuantity);

    boolean reserve(long productId, int requestedQuantity);

    /**
     * Moves reserved units back to available and returns how many moved. That is fewer than
     * requested when fewer are reserved.
     */
    int release(long productId, int requestedQuantity);

    Optional<InventorySnapshot> findByProductId(long productId);
}
