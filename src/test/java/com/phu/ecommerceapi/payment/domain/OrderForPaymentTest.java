package com.phu.ecommerceapi.payment.domain;

import com.phu.ecommerceapi.order.domain.OrderStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OrderForPaymentTest {

    private static final long OWNER = 7L;

    @Test
    void ownerMayPayAPendingOrderWithAPositiveTotal() {
        assertThat(order(OrderStatus.PENDING_PAYMENT, "25.00").refusalFor(OWNER)).isEmpty();
    }

    @Test
    void ownerMayPayAgainAfterEarlierAttemptsFailed() {
        assertThat(order(Set.of(PaymentStatus.FAILED)).refusalFor(OWNER)).isEmpty();
    }

    @Test
    void anotherCustomerIsRefusedBeforeTheOrderStateIsRevealed() {
        OrderForPayment paidOrder = new OrderForPayment(
                UUID.randomUUID(),
                OWNER,
                OrderStatus.PAID,
                new BigDecimal("25.00"),
                "USD",
                Set.of(PaymentStatus.SUCCEEDED)
        );

        assertThat(paidOrder.refusalFor(OWNER + 1)).contains(PaymentRefusal.NOT_OWNER);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = "PENDING_PAYMENT", mode = EnumSource.Mode.EXCLUDE)
    void orderThatIsNoLongerAwaitingPaymentIsRefused(OrderStatus status) {
        assertThat(order(status, "25.00").refusalFor(OWNER)).contains(PaymentRefusal.ORDER_NOT_PAYABLE);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "0.00", "-1.00"})
    void orderWithoutAPositiveTotalIsRefused(String total) {
        assertThat(order(OrderStatus.PENDING_PAYMENT, total).refusalFor(OWNER))
                .contains(PaymentRefusal.TOTAL_NOT_POSITIVE);
    }

    @Test
    void attemptStillInProgressIsRefused() {
        assertThat(order(Set.of(PaymentStatus.PENDING, PaymentStatus.PROVIDER_TIMEOUT)).refusalFor(OWNER))
                .contains(PaymentRefusal.ATTEMPT_IN_PROGRESS);
    }

    @Test
    void attemptWithAnUnknownOutcomeIsRefusedBecauseItMayHaveCharged() {
        assertThat(order(Set.of(PaymentStatus.PROVIDER_TIMEOUT, PaymentStatus.SUCCEEDED)).refusalFor(OWNER))
                .contains(PaymentRefusal.OUTCOME_UNKNOWN);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = {"PROVIDER_SUCCEEDED_LEDGER_PENDING", "SUCCEEDED", "REFUNDED"})
    void orderThatWasAlreadyPaidIsRefused(PaymentStatus earlier) {
        assertThat(order(Set.of(PaymentStatus.FAILED, earlier)).refusalFor(OWNER))
                .contains(PaymentRefusal.ALREADY_PAID);
    }

    private static OrderForPayment order(OrderStatus status, String total) {
        return new OrderForPayment(
                UUID.randomUUID(),
                OWNER,
                status,
                total == null ? null : new BigDecimal(total),
                "USD",
                Set.of()
        );
    }

    private static OrderForPayment order(Set<PaymentStatus> earlierAttemptStatuses) {
        return new OrderForPayment(
                UUID.randomUUID(),
                OWNER,
                OrderStatus.PENDING_PAYMENT,
                new BigDecimal("25.00"),
                "USD",
                earlierAttemptStatuses
        );
    }
}
