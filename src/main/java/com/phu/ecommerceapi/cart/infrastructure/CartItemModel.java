package com.phu.ecommerceapi.cart.infrastructure;

import com.phu.ecommerceapi.cart.application.CartItemSnapshot;
import com.phu.ecommerceapi.catalog.application.CartProductSnapshot;
import com.phu.ecommerceapi.shared.domain.Money;
import com.phu.ecommerceapi.shared.domain.Quantity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "cart_item_model")
public class CartItemModel {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private long id;

    @Column(nullable = false)
    private long productId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "cart_id", nullable = false)
    private CartModel cart;

    @Column(nullable = false)
    private int quantity;

    protected CartItemModel() {
    }

    private CartItemModel(CartModel cart, long productId, int quantity) {
        this.cart = cart;
        this.productId = productId;
        setQuantity(quantity);
    }

    public static CartItemModel create(CartModel cart, long productId, int quantity) {
        return new CartItemModel(cart, productId, quantity);
    }

    public long getId() {
        return id;
    }

    public CartModel getCart() {
        return cart;
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Cart item quantity must be positive");
        }
        this.quantity = quantity;
    }

    public long getProductId() {
        return productId;
    }

    /**
     * Describes this line with the product's current name, price and availability from the catalog.
     */
    public CartItemSnapshot snapshot(CartProductSnapshot product) {
        return new CartItemSnapshot(
                productId,
                product.name(),
                quantity,
                product.price(),
                lineTotal(product),
                product.active()
        );
    }

    public Money lineTotal(CartProductSnapshot product) {
        return product.price().multiply(Quantity.of(quantity));
    }
}
