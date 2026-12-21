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

class PaymentForRefundTest {

    private static final long OWNER = 7L;

    @Test
    void ownerMayRefundAConfirmedPaymentOfAPaidOrder() {
        assertThat(payment(Set.of()).refusalFor(OWNER)).isEmpty();
    }

    @Test
    void ownerMayRetryAfterEarlierRefundsFailed() {
        assertThat(payment(Set.of(RefundStatus.FAILED)).refusalFor(OWNER)).isEmpty();
    }

    @Test
    void anotherCustomerIsRefusedBeforeThePaymentStateIsRevealed() {
        PaymentForRefund refunded = new PaymentForRefund(
                UUID.randomUUID(),
                OWNER,
                PaymentStatus.REFUNDED,
                OrderStatus.REFUNDED,
                "fake",
                true,
                new BigDecimal("25.00"),
                Set.of(RefundStatus.SUCCEEDED)
        );

        assertThat(refunded.refusalFor(OWNER + 1)).contains(RefundRefusal.NOT_OWNER);
    }

    @ParameterizedTest
    @EnumSource(value = PaymentStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void paymentThatDidNotSucceedIsRefused(PaymentStatus status) {
        PaymentForRefund payment = payment(status, OrderStatus.PAID, true, "25.00", Set.of());

        assertThat(payment.refusalFor(OWNER)).contains(RefundRefusal.PAYMENT_NOT_REFUNDABLE);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = "PAID", mode = EnumSource.Mode.EXCLUDE)
    void paymentOfAnOrderThatIsNotPaidIsRefused(OrderStatus orderStatus) {
        PaymentForRefund payment = payment(PaymentStatus.SUCCEEDED, orderStatus, true, "25.00", Set.of());

        assertThat(payment.refusalFor(OWNER)).contains(RefundRefusal.ORDER_NOT_REFUNDABLE);
    }

    @Test
    void paymentTheProviderNeverConfirmedIsRefused() {
        PaymentForRefund payment = payment(PaymentStatus.SUCCEEDED, OrderStatus.PAID, false, "25.00", Set.of());

        assertThat(payment.refusalFor(OWNER)).contains(RefundRefusal.MISSING_PROVIDER_CONFIRMATION);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"0", "0.00", "-1.00"})
    void paymentWithoutAPositiveAmountIsRefused(String amount) {
        PaymentForRefund payment = payment(PaymentStatus.SUCCEEDED, OrderStatus.PAID, true, amount, Set.of());

        assertThat(payment.refusalFor(OWNER)).contains(RefundRefusal.AMOUNT_NOT_POSITIVE);
    }

    @ParameterizedTest
    @EnumSource(value = RefundStatus.class, names = "FAILED", mode = EnumSource.Mode.EXCLUDE)
    void refundThatHasNotFailedBlocksAnother(RefundStatus earlier) {
        assertThat(payment(Set.of(RefundStatus.FAILED, earlier)).refusalFor(OWNER))
                .contains(RefundRefusal.ALREADY_REFUNDING);
    }

    private static PaymentForRefund payment(Set<RefundStatus> earlierRefundStatuses) {
        return payment(PaymentStatus.SUCCEEDED, OrderStatus.PAID, true, "25.00", earlierRefundStatuses);
    }

    private static PaymentForRefund payment(
            PaymentStatus status,
            OrderStatus orderStatus,
            boolean providerConfirmed,
            String amount,
            Set<RefundStatus> earlierRefundStatuses
    ) {
        return new PaymentForRefund(
                UUID.randomUUID(),
                OWNER,
                status,
                orderStatus,
                "fake",
                providerConfirmed,
                amount == null ? null : new BigDecimal(amount),
                earlierRefundStatuses
        );
    }
}
