package com.phu.ecommerceapi.reconciliation.infrastructure;

import com.phu.ecommerceapi.payment.infrastructure.PaymentRecord;
import com.phu.ecommerceapi.reconciliation.application.PaymentReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.ProviderReconciliationReference;
import com.phu.ecommerceapi.reconciliation.application.ProviderWebhookReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.RefundReconciliationItem;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * What reconciliation reads from the payment module: payments, refunds and provider webhook events. The queries
 * live here, so the payment module does not depend on reconciliation.
 */
interface PaymentReconciliationRepository extends Repository<PaymentRecord, UUID> {

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.PaymentReconciliationItem(
                payment.id,
                payment.amount,
                payment.currency,
                payment.status,
                payment.providerCode,
                payment.providerPaymentId
            )
            from PaymentRecord payment
            where (:afterIdExclusive is null or payment.id > :afterIdExclusive)
            order by payment.id asc
            """)
    List<PaymentReconciliationItem> findPaymentPage(
            @Param("afterIdExclusive") UUID afterIdExclusive,
            Pageable pageable
    );

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.PaymentReconciliationItem(
                payment.id,
                payment.amount,
                payment.currency,
                payment.status,
                payment.providerCode,
                payment.providerPaymentId
            )
            from PaymentRecord payment
            where payment.id in :paymentIds
            """)
    List<PaymentReconciliationItem> findPaymentsByIds(@Param("paymentIds") Collection<UUID> paymentIds);

    @Query("""
            select payment.id
            from PaymentRecord payment
            where payment.id in :paymentIds
            """)
    List<UUID> findExistingPaymentIds(@Param("paymentIds") Collection<UUID> paymentIds);

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.ProviderReconciliationReference(
                payment.providerCode,
                payment.providerPaymentId
            )
            from PaymentRecord payment
            where payment.providerCode in :providerCodes
              and payment.providerPaymentId in :providerPaymentIds
            """)
    List<ProviderReconciliationReference> findPaymentProviderReferences(
            @Param("providerCodes") Collection<String> providerCodes,
            @Param("providerPaymentIds") Collection<String> providerPaymentIds
    );

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.RefundReconciliationItem(
                refund.id,
                payment.id,
                refund.amount,
                refund.currency,
                refund.status,
                refund.providerCode,
                refund.providerRefundId
            )
            from RefundRecord refund
            join refund.payment payment
            where (:afterIdExclusive is null or refund.id > :afterIdExclusive)
            order by refund.id asc
            """)
    List<RefundReconciliationItem> findRefundPage(
            @Param("afterIdExclusive") UUID afterIdExclusive,
            Pageable pageable
    );

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.RefundReconciliationItem(
                refund.id,
                payment.id,
                refund.amount,
                refund.currency,
                refund.status,
                refund.providerCode,
                refund.providerRefundId
            )
            from RefundRecord refund
            join refund.payment payment
            where refund.id in :refundIds
            """)
    List<RefundReconciliationItem> findRefundsByIds(@Param("refundIds") Collection<UUID> refundIds);

    @Query("""
            select refund.id
            from RefundRecord refund
            where refund.id in :refundIds
            """)
    List<UUID> findExistingRefundIds(@Param("refundIds") Collection<UUID> refundIds);

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.ProviderReconciliationReference(
                refund.providerCode,
                refund.providerRefundId
            )
            from RefundRecord refund
            where refund.providerCode in :providerCodes
              and refund.providerRefundId in :providerRefundIds
            """)
    List<ProviderReconciliationReference> findRefundProviderReferences(
            @Param("providerCodes") Collection<String> providerCodes,
            @Param("providerRefundIds") Collection<String> providerRefundIds
    );

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.ProviderWebhookReconciliationItem(
                event.id,
                event.providerName,
                event.eventType,
                event.processingStatus,
                event.providerObjectId,
                event.providerObjectType
            )
            from ProviderWebhookEventRecord event
            where (:afterIdExclusive is null or event.id > :afterIdExclusive)
            order by event.id asc
            """)
    List<ProviderWebhookReconciliationItem> findProviderWebhookEventPage(
            @Param("afterIdExclusive") UUID afterIdExclusive,
            Pageable pageable
    );
}
