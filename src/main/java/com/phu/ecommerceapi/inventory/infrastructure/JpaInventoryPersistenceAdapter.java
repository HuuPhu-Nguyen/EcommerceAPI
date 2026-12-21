package com.phu.ecommerceapi.inventory.infrastructure;

import com.phu.ecommerceapi.inventory.application.InventoryPersistencePort;
import com.phu.ecommerceapi.inventory.application.InventorySnapshot;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class JpaInventoryPersistenceAdapter implements InventoryPersistencePort {

    private final InventoryRepository inventoryRepository;

    public JpaInventoryPersistenceAdapter(InventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    @Override
    public InventorySnapshot initialize(long productId, int availableQuantity) {
        InventoryRecord inventory = inventoryRepository.save(new InventoryRecord(productId, availableQuantity, 0));
        return toSnapshot(inventory);
    }

    @Override
    public InventorySnapshot setAvailableQuantity(long productId, int availableQuantity) {
        InventoryRecord inventory = findForUpdate(productId);
        inventory.setAvailableQuantity(availableQuantity);
        return toSnapshot(inventory);
    }

    @Override
    public boolean reserve(long productId, int requestedQuantity) {
        return inventoryRepository.reserve(productId, requestedQuantity) == 1;
    }

    @Override
    public int release(long productId, int requestedQuantity) {
        return findForUpdate(productId).release(requestedQuantity);
    }

    @Override
    public Optional<InventorySnapshot> findByProductId(long productId) {
        return inventoryRepository.findById(productId)
                .map(this::toSnapshot);
    }

    private InventoryRecord findForUpdate(long productId) {
        return inventoryRepository.findByProductIdForUpdate(productId)
                .orElseThrow(() -> new IllegalStateException(
                        "Inventory row missing for product " + productId
                ));
    }

    private InventorySnapshot toSnapshot(InventoryRecord inventory) {
        return new InventorySnapshot(
                inventory.getProductId(),
                inventory.getAvailableQuantity(),
                inventory.getReservedQuantity()
        );
    }
}
