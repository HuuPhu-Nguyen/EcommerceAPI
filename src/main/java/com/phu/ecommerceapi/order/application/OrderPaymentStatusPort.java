package com.phu.ecommerceapi.order.application;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface OrderPaymentStatusPort {

    /**
     * Returns orders created before the cutoff that still await payment and whose payment attempts,
     * if any, have all failed. Oldest first.
     */
    List<UUID> findUnpaidOrderIds(OffsetDateTime createdBefore, int limit);

    /**
     * Returns whether a payment for the order succeeded or still could.
     */
    boolean hasOpenOrSuccessfulPayment(UUID orderId);
}
