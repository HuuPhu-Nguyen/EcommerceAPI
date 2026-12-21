package com.phu.ecommerceapi.audit.application;

public record AuditHashVerificationResponse(
        boolean verified,
        long checkedEvents,
        Long brokenEventId,
        String latestHash,
        String message
) {

    public static AuditHashVerificationResponse verified(long checkedEvents, String latestHash) {
        return new AuditHashVerificationResponse(true, checkedEvents, null, latestHash, "Audit hash chain is valid");
    }

    public static AuditHashVerificationResponse broken(long checkedEvents, Long brokenEventId, String message) {
        return new AuditHashVerificationResponse(false, checkedEvents, brokenEventId, null, message);
    }
}
