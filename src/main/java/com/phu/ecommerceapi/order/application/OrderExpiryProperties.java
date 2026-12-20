package com.phu.ecommerceapi.order.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.order-expiry")
public record OrderExpiryProperties(
        @Min(1) @Max(10_080) int paymentWindowMinutes,
        @Min(1) @Max(1_000) int batchSize
) {
}
