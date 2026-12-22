package com.phu.ecommerceapi.cart.infrastructure;

import com.phu.ecommerceapi.cart.application.CartItemSnapshot;
import com.phu.ecommerceapi.catalog.application.CartProductSnapshot;
import com.phu.ecommerceapi.shared.api.NotFoundException;
import com.phu.ecommerceapi.shared.domain.Money;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Entity
@Table(name = "cart_model")
public class CartModel {

    private static final Currency DEFAULT_CURRENCY = Currency.getInstance("USD");

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "cart_model_seq")
    @SequenceGenerator(name = "cart_model_seq", sequenceName = "cart_model_seq", allocationSize = 50)
    private long id;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal total = BigDecimal.ZERO.setScale(2);

    @Column(nullable = false, length = 3)
    private String currency = DEFAULT_CURRENCY.getCurrencyCode();

    @Version
    @Column(nullable = false)
    private long version;

    @OneToMany(mappedBy = "cart", orphanRemoval = true, cascade = CascadeType.ALL)
    private List<CartItemModel> items = new ArrayList<>();

    @Column(nullable = false)
    private long ownerId;

    protected CartModel() {
    }

    public CartModel(long ownerId) {
        this.ownerId = ownerId;
    }

    public long getId() {
        return id;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public String getCurrency() {
        return currency;
    }

    public long getVersion() {
        return version;
    }

    public List<CartItemModel> getItems() {
        return items;
    }

    public long getOwnerId() {
        return ownerId;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    public int quantityForProduct(long productId) {
        return findItem(productId)
                .map(CartItemModel::getQuantity)
                .orElse(0);
    }

    /**
     * Adds the product and reprices the cart. {@code products} holds the catalog's current details for every
     * product in the cart, this one included.
     */
    public void addItem(CartProductSnapshot product, int quantity, Map<Long, CartProductSnapshot> products) {
        if (items.isEmpty()) {
            currency = product.price().currency().getCurrencyCode();
        }
        Optional<CartItemModel> existingItem = findItem(product.id());
        if (existingItem.isPresent()) {
            CartItemModel item = existingItem.get();
            item.setQuantity(item.getQuantity() + quantity);
        } else {
            items.add(CartItemModel.create(this, product.id(), quantity));
        }
        recalculateTotal(products);
    }

    public void updateItemQuantity(long productId, int quantity, Map<Long, CartProductSnapshot> products) {
        CartItemModel item = findItem(productId)
                .orElseThrow(() -> new NotFoundException("Cart item not found"));
        item.setQuantity(quantity);
        recalculateTotal(products);
    }

    public void removeItem(long productId, Map<Long, CartProductSnapshot> products) {
        CartItemModel item = findItem(productId)
                .orElseThrow(() -> new NotFoundException("Cart item not found"));
        items.remove(item);
        recalculateTotal(products);
    }

    public void clear() {
        items.clear();
        recalculateTotal(Map.of());
    }

    public List<Long> productIds() {
        return items.stream()
                .map(CartItemModel::getProductId)
                .toList();
    }

    public List<CartItemSnapshot> itemSnapshots(Map<Long, CartProductSnapshot> products) {
        return items.stream()
                .map(item -> item.snapshot(productOf(item, products)))
                .toList();
    }

    /**
     * Returns the total at the catalog's current prices. The stored total only changes when the cart does, so it
     * is out of date after a price change. A cart with a line in another currency cannot be checked out, and
     * reports its stored total.
     */
    public Money currentTotal(Map<Long, CartProductSnapshot> products) {
        Currency cartCurrency = Currency.getInstance(currency);
        Money currentTotal = Money.zero(cartCurrency);
        for (CartItemModel item : items) {
            Money lineTotal = item.lineTotal(productOf(item, products));
            if (!lineTotal.currency().equals(cartCurrency)) {
                return Money.of(total, currency);
            }
            currentTotal = currentTotal.add(lineTotal);
        }
        return currentTotal;
    }

    private Optional<CartItemModel> findItem(long productId) {
        return items.stream()
                .filter(item -> item.getProductId() == productId)
                .findFirst();
    }

    private void recalculateTotal(Map<Long, CartProductSnapshot> products) {
        Money totalMoney = Money.zero(Currency.getInstance(currency));
        for (CartItemModel item : items) {
            totalMoney = totalMoney.add(item.lineTotal(productOf(item, products)));
        }
        total = totalMoney.amount();
    }

    private static CartProductSnapshot productOf(CartItemModel item, Map<Long, CartProductSnapshot> products) {
        CartProductSnapshot product = products.get(item.getProductId());
        if (product == null) {
            throw new IllegalStateException("No catalog details for product " + item.getProductId());
        }
        return product;
    }
}
