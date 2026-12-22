package com.phu.ecommerceapi.cart.infrastructure;

import com.phu.ecommerceapi.catalog.application.CartProductSnapshot;
import com.phu.ecommerceapi.shared.domain.Money;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CartModelTest {

    private static final CartProductSnapshot KEYBOARD =
            new CartProductSnapshot(1L, "Keyboard", Money.of("10.00", "USD"), true);

    @Test
    void currentTotalUsesTheCatalogsCurrentPrices() {
        CartModel cart = cartWithTwoKeyboards();
        CartProductSnapshot repriced = new CartProductSnapshot(1L, "Keyboard", Money.of("12.50", "USD"), true);

        Money total = cart.currentTotal(Map.of(1L, repriced));

        assertThat(total.amount()).isEqualByComparingTo("25.00");
        assertThat(total.currency().getCurrencyCode()).isEqualTo("USD");
        assertThat(cart.getTotal()).isEqualByComparingTo("20.00");
    }

    @Test
    void cartWithALineInAnotherCurrencyReportsItsStoredTotal() {
        CartModel cart = cartWithTwoKeyboards();
        CartProductSnapshot nowInEuros = new CartProductSnapshot(1L, "Keyboard", Money.of("9.00", "EUR"), true);

        Money total = cart.currentTotal(Map.of(1L, nowInEuros));

        assertThat(total.amount()).isEqualByComparingTo("20.00");
        assertThat(total.currency().getCurrencyCode()).isEqualTo("USD");
    }

    private static CartModel cartWithTwoKeyboards() {
        CartModel cart = new CartModel(7L);
        cart.addItem(KEYBOARD, 2, new HashMap<>(Map.of(1L, KEYBOARD)));
        return cart;
    }
}
