package com.phu.ecommerceapi.order.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.order-expiry.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class OrderExpiryJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderExpiryJob.class);

    private final OrderExpiryService orderExpiryService;

    public OrderExpiryJob(OrderExpiryService orderExpiryService) {
        this.orderExpiryService = orderExpiryService;
    }

    @Scheduled(fixedDelayString = "${app.order-expiry.fixed-delay-ms:60000}")
    public void expireUnpaidOrders() {
        int expired = orderExpiryService.expireUnpaidOrders();
        if (expired > 0) {
            LOGGER.info("Cancelled {} unpaid orders and returned their stock", expired);
        }
    }
}
