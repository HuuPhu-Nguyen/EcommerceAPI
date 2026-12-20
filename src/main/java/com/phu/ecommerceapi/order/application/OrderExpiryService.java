package com.phu.ecommerceapi.order.application;

import com.phu.ecommerceapi.audit.application.AuditEventCommand;
import com.phu.ecommerceapi.audit.application.AuditEventRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Cancels orders that were not paid in time and returns their stock. Several nodes can run this at
 * once, because every order is checked again under its row lock.
 */
@Service
public class OrderExpiryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderExpiryService.class);
    private static final String ORDER_RESOURCE_TYPE = "ORDER";

    private final OrderPersistencePort orderPersistencePort;
    private final OrderPaymentStatusPort orderPaymentStatusPort;
    private final OrderStockReleaseService orderStockReleaseService;
    private final AuditEventRecorder auditEventRecorder;
    private final OrderExpiryProperties properties;
    private final TransactionTemplate transactionTemplate;

    public OrderExpiryService(
            OrderPersistencePort orderPersistencePort,
            OrderPaymentStatusPort orderPaymentStatusPort,
            OrderStockReleaseService orderStockReleaseService,
            AuditEventRecorder auditEventRecorder,
            OrderExpiryProperties properties,
            PlatformTransactionManager transactionManager
    ) {
        this.orderPersistencePort = orderPersistencePort;
        this.orderPaymentStatusPort = orderPaymentStatusPort;
        this.orderStockReleaseService = orderStockReleaseService;
        this.auditEventRecorder = auditEventRecorder;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public int expireUnpaidOrders() {
        OffsetDateTime createdBefore = OffsetDateTime.now().minusMinutes(properties.paymentWindowMinutes());
        int expired = 0;
        for (UUID orderId : orderPaymentStatusPort.findUnpaidOrderIds(createdBefore, properties.batchSize())) {
            if (expireInOwnTransaction(orderId)) {
                expired++;
            }
        }
        return expired;
    }

    private boolean expireInOwnTransaction(UUID orderId) {
        try {
            return Boolean.TRUE.equals(transactionTemplate.execute(status -> expire(orderId)));
        } catch (RuntimeException exception) {
            LOGGER.error("Unpaid order {} could not be expired and will be retried", orderId, exception);
            return false;
        }
    }

    private boolean expire(UUID orderId) {
        // Lock first, then look for payments. A payment that got the lock earlier is visible by now,
        // and one that gets it later finds the order cancelled.
        if (!orderPersistencePort.lockIfAwaitingPayment(orderId)
                || orderPaymentStatusPort.hasOpenOrSuccessfulPayment(orderId)) {
            return false;
        }
        orderPersistencePort.cancel(orderId);
        orderStockReleaseService.releaseStock(orderId);
        auditEventRecorder.record(new AuditEventCommand(
                null,
                "ORDER_EXPIRED",
                ORDER_RESOURCE_TYPE,
                orderId.toString(),
                "status=CANCELLED; reason=payment window elapsed"
        ));
        return true;
    }
}
