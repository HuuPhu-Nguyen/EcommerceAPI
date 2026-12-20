package com.phu.ecommerceapi.payment.infrastructure;

import com.phu.ecommerceapi.payment.domain.PaymentStatus;
import com.phu.ecommerceapi.payment.application.PaymentWebhookAttempt;
import com.phu.ecommerceapi.payment.application.UnknownProviderOutcome;
import com.phu.ecommerceapi.reconciliation.application.PaymentReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.ProviderReconciliationReference;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRecordRepository extends JpaRepository<PaymentRecord, UUID> {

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
    List<PaymentReconciliationItem> findPageForReconciliation(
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
    List<PaymentReconciliationItem> findByIdsForReconciliation(@Param("paymentIds") Collection<UUID> paymentIds);

    @Query("""
            select payment.id
            from PaymentRecord payment
            where payment.id in :paymentIds
            """)
    List<UUID> findExistingIdsForReconciliation(@Param("paymentIds") Collection<UUID> paymentIds);

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.ProviderReconciliationReference(
                payment.providerCode,
                payment.providerPaymentId
            )
            from PaymentRecord payment
            where payment.providerCode in :providerCodes
              and payment.providerPaymentId in :providerPaymentIds
            """)
    List<ProviderReconciliationReference> findProviderReferencesForReconciliation(
            @Param("providerCodes") Collection<String> providerCodes,
            @Param("providerPaymentIds") Collection<String> providerPaymentIds
    );

    Optional<PaymentRecord> findByOrderId(UUID orderId);

    Optional<PaymentRecord> findFirstByOrderIdOrderByCreatedAtDesc(UUID orderId);

    boolean existsByOrderIdAndStatus(UUID orderId, PaymentStatus status);

    @Query("""
            select count(payment) > 0
            from PaymentRecord payment
            where payment.order.id = :orderId
              and payment.status in :statuses
            """)
    boolean existsByOrderIdAndStatusIn(
            @Param("orderId") UUID orderId,
            @Param("statuses") Collection<PaymentStatus> statuses
    );

    boolean existsByOrderIdAndStatusNot(UUID orderId, PaymentStatus status);

    @Query("""
            select customerOrder.id
            from CustomerOrderRecord customerOrder
            where customerOrder.status = com.phu.ecommerceapi.order.domain.OrderStatus.PENDING_PAYMENT
              and customerOrder.createdAt < :createdBefore
              and not exists (
                select payment.id
                from PaymentRecord payment
                where payment.order = customerOrder
                  and payment.status <> com.phu.ecommerceapi.payment.domain.PaymentStatus.FAILED
              )
            order by customerOrder.createdAt asc
            """)
    List<UUID> findUnpaidOrderIds(@Param("createdBefore") OffsetDateTime createdBefore, Pageable pageable);

    // A payment still pending without a provider id was cut off before we could save the answer.
    @Query("""
            select new com.phu.ecommerceapi.payment.application.UnknownProviderOutcome(
                payment.id,
                payment.providerCode,
                payment.providerPaymentId,
                payment.createdAt
            )
            from PaymentRecord payment
            where payment.status = com.phu.ecommerceapi.payment.domain.PaymentStatus.PROVIDER_TIMEOUT
               or (
                payment.status = com.phu.ecommerceapi.payment.domain.PaymentStatus.PENDING
                and payment.providerPaymentId is null
               )
            order by payment.createdAt asc
            """)
    List<UnknownProviderOutcome> findUnknownOutcomes(Pageable pageable);

    Optional<PaymentRecord> findByProviderCodeAndProviderPaymentId(String providerCode, String providerPaymentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select payment
            from PaymentRecord payment
            where payment.providerCode = :providerCode
              and payment.providerPaymentId = :providerPaymentId
            """)
    Optional<PaymentRecord> findForUpdateByProviderCodeAndProviderPaymentId(
            @Param("providerCode") String providerCode,
            @Param("providerPaymentId") String providerPaymentId
    );

    @Query("""
            select payment
            from PaymentRecord payment
            join fetch payment.order customerOrder
            join fetch customerOrder.customer
            where payment.id = :paymentId
            """)
    Optional<PaymentRecord> findWithOrderById(@Param("paymentId") UUID paymentId);

    @Query("""
            select new com.phu.ecommerceapi.payment.application.PaymentWebhookAttempt(
                payment.id,
                payment.status,
                payment.providerPaymentId
            )
            from PaymentRecord payment
            where payment.id = :paymentId
              and payment.providerCode = :providerCode
              and (
                :providerPaymentId is null
                or payment.providerPaymentId is null
                or payment.providerPaymentId = :providerPaymentId
              )
            """)
    Optional<PaymentWebhookAttempt> findWebhookAttemptByIdAndProvider(
            @Param("paymentId") UUID paymentId,
            @Param("providerCode") String providerCode,
            @Param("providerPaymentId") String providerPaymentId
    );

    @Query("""
            select new com.phu.ecommerceapi.payment.application.PaymentWebhookAttempt(
                payment.id,
                payment.status,
                payment.providerPaymentId
            )
            from PaymentRecord payment
            where payment.providerCode = :providerCode
              and payment.providerPaymentId = :providerPaymentId
            """)
    Optional<PaymentWebhookAttempt> findWebhookAttemptByProviderReference(
            @Param("providerCode") String providerCode,
            @Param("providerPaymentId") String providerPaymentId
    );

    @Query(
            value = """
                    select id
                    from payment_record
                    where id = :paymentId
                    for update
                    """,
            nativeQuery = true
    )
    Optional<UUID> lockById(@Param("paymentId") UUID paymentId);
}
