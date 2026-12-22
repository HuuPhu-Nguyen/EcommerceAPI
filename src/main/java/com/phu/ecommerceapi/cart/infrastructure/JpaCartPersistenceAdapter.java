package com.phu.ecommerceapi.cart.infrastructure;

import com.phu.ecommerceapi.cart.application.CartPersistencePort;
import com.phu.ecommerceapi.cart.application.CartSnapshot;
import com.phu.ecommerceapi.cart.application.MutableCart;
import com.phu.ecommerceapi.catalog.application.CartProductLookupPort;
import com.phu.ecommerceapi.catalog.application.CartProductSnapshot;
import com.phu.ecommerceapi.customer.application.CustomerIdentity;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

@Component
public class JpaCartPersistenceAdapter implements CartPersistencePort {

    private final CartRepo cartRepo;
    private final CartProductLookupPort cartProductLookupPort;

    public JpaCartPersistenceAdapter(CartRepo cartRepo, CartProductLookupPort cartProductLookupPort) {
        this.cartRepo = cartRepo;
        this.cartProductLookupPort = cartProductLookupPort;
    }

    @Override
    public CartSnapshot create(CustomerIdentity owner) {
        return toSnapshot(cartRepo.save(new CartModel(owner.id())), Map.of());
    }

    @Override
    public Optional<CartSnapshot> findWithItemsById(long cartId) {
        return cartRepo.findWithItemsById(cartId)
                .map(cart -> toSnapshot(cart, productsIn(cart)));
    }

    @Override
    public <T> Optional<T> updateWithItemsForMutation(long cartId, Function<MutableCart, T> mutation) {
        return updateCart(findLockedWithItems(cartId), mutation);
    }

    @Override
    public <T> Optional<T> updateWithItemsForCheckout(long cartId, Function<MutableCart, T> mutation) {
        return updateCart(findLockedWithItems(cartId), mutation);
    }

    private Optional<CartModel> findLockedWithItems(long cartId) {
        return cartRepo.lockById(cartId)
                .flatMap(ignored -> cartRepo.findWithItemsById(cartId));
    }

    private <T> Optional<T> updateCart(Optional<CartModel> foundCart, Function<MutableCart, T> mutation) {
        return foundCart.map(cart -> {
            T result = mutation.apply(new JpaMutableCart(cart, productsIn(cart)));
            cartRepo.save(cart);
            return result;
        });
    }

    /**
     * Returns the catalog's current details for the cart's products, in a map the caller may add to.
     */
    private Map<Long, CartProductSnapshot> productsIn(CartModel cart) {
        Map<Long, CartProductSnapshot> products = new HashMap<>();
        for (CartProductSnapshot product : cartProductLookupPort.findForCart(cart.productIds())) {
            products.put(product.id(), product);
        }
        return products;
    }

    private CartSnapshot toSnapshot(CartModel cart, Map<Long, CartProductSnapshot> products) {
        return new CartSnapshot(
                cart.getId(),
                cart.getOwnerId(),
                cart.currentTotal(products),
                cart.getCurrency(),
                cart.itemSnapshots(products)
        );
    }

    private final class JpaMutableCart implements MutableCart {

        private final CartModel cart;
        private final Map<Long, CartProductSnapshot> products;

        private JpaMutableCart(CartModel cart, Map<Long, CartProductSnapshot> products) {
            this.cart = cart;
            this.products = products;
        }

        @Override
        public CartSnapshot snapshot() {
            return toSnapshot(cart, products);
        }

        @Override
        public int quantityForProduct(long productId) {
            return cart.quantityForProduct(productId);
        }

        @Override
        public void addItem(CartProductSnapshot product, int quantity) {
            // A product already in the cart keeps the details loaded with the cart.
            products.putIfAbsent(product.id(), product);
            cart.addItem(product, quantity, products);
        }

        @Override
        public void updateItemQuantity(CartProductSnapshot product, int quantity) {
            cart.updateItemQuantity(product.id(), quantity, products);
        }

        @Override
        public void removeItem(long productId) {
            cart.removeItem(productId, products);
        }

        @Override
        public void clear() {
            cart.clear();
        }
    }
}
