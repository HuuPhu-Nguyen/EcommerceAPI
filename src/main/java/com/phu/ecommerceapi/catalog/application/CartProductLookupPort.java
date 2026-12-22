package com.phu.ecommerceapi.catalog.application;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CartProductLookupPort {

    Optional<CartProductSnapshot> findActiveForCart(long productId);

    /**
     * Returns the products with these ids, including ones no longer for sale, so a cart can still show them and
     * checkout can refuse them.
     */
    List<CartProductSnapshot> findForCart(Collection<Long> productIds);
}
