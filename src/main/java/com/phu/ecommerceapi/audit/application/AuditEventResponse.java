package com.phu.ecommerceapi.audit.application;

import java.time.Instant;

/**
 * An audit event as readers see it: the actor's email and sensitive details are masked.
 */
public record AuditEventResponse(
        Long id,
        String actorSubject,
        String action,
        String resourceType,
        String resourceId,
        String details,
        String requestId,
        String externalCorrelationId,
        String ipAddress,
        String userAgent,
        Instant createdAt,
        String previousHash,
        String eventHash,
        String eventSignature
) {
}
