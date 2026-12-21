package com.phu.ecommerceapi.reconciliation.infrastructure;

import com.phu.ecommerceapi.reconciliation.application.LedgerEntryReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.LedgerTransactionReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.LedgerTransactionLookupKey;
import com.phu.ecommerceapi.reconciliation.application.PaymentReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.ProviderReconciliationReference;
import com.phu.ecommerceapi.reconciliation.application.ProviderWebhookReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.ReconciliationReadPort;
import com.phu.ecommerceapi.reconciliation.application.RefundReconciliationItem;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class JpaReconciliationReadAdapter implements ReconciliationReadPort {

    private final PaymentReconciliationRepository paymentQueries;
    private final LedgerReconciliationRepository ledgerQueries;

    JpaReconciliationReadAdapter(
            PaymentReconciliationRepository paymentQueries,
            LedgerReconciliationRepository ledgerQueries
    ) {
        this.paymentQueries = paymentQueries;
        this.ledgerQueries = ledgerQueries;
    }

    @Override
    public List<PaymentReconciliationItem> findPaymentsAfterId(UUID afterIdExclusive, int limit) {
        return paymentQueries.findPaymentPage(afterIdExclusive, page(limit));
    }

    @Override
    public List<PaymentReconciliationItem> findPaymentsByIds(Collection<UUID> paymentIds) {
        if (paymentIds == null || paymentIds.isEmpty()) {
            return List.of();
        }
        return paymentQueries.findPaymentsByIds(paymentIds);
    }

    @Override
    public Set<UUID> findPaymentIdsByIds(Collection<UUID> paymentIds) {
        if (paymentIds == null || paymentIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(paymentQueries.findExistingPaymentIds(paymentIds));
    }

    @Override
    public Set<ProviderReconciliationReference> findPaymentProviderReferences(
            Collection<ProviderReconciliationReference> providerReferences
    ) {
        if (providerReferences == null || providerReferences.isEmpty()) {
            return Set.of();
        }
        Set<ProviderReconciliationReference> requested = Set.copyOf(providerReferences);
        List<String> providerCodes = values(requested, ProviderReconciliationReference::providerCode);
        List<String> providerPaymentIds = values(requested, ProviderReconciliationReference::providerObjectId);
        return ledgerSafeSet(paymentQueries.findPaymentProviderReferences(
                providerCodes,
                providerPaymentIds
        ), requested);
    }

    @Override
    public List<RefundReconciliationItem> findRefundsAfterId(UUID afterIdExclusive, int limit) {
        return paymentQueries.findRefundPage(afterIdExclusive, page(limit));
    }

    @Override
    public List<RefundReconciliationItem> findRefundsByIds(Collection<UUID> refundIds) {
        if (refundIds == null || refundIds.isEmpty()) {
            return List.of();
        }
        return paymentQueries.findRefundsByIds(refundIds);
    }

    @Override
    public Set<UUID> findRefundIdsByIds(Collection<UUID> refundIds) {
        if (refundIds == null || refundIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(paymentQueries.findExistingRefundIds(refundIds));
    }

    @Override
    public Set<ProviderReconciliationReference> findRefundProviderReferences(
            Collection<ProviderReconciliationReference> providerReferences
    ) {
        if (providerReferences == null || providerReferences.isEmpty()) {
            return Set.of();
        }
        Set<ProviderReconciliationReference> requested = Set.copyOf(providerReferences);
        List<String> providerCodes = values(requested, ProviderReconciliationReference::providerCode);
        List<String> providerRefundIds = values(requested, ProviderReconciliationReference::providerObjectId);
        return ledgerSafeSet(paymentQueries.findRefundProviderReferences(
                providerCodes,
                providerRefundIds
        ), requested);
    }

    @Override
    public List<ProviderWebhookReconciliationItem> findProviderWebhookEventsAfterId(UUID afterIdExclusive, int limit) {
        return paymentQueries.findProviderWebhookEventPage(afterIdExclusive, page(limit));
    }

    @Override
    public List<LedgerTransactionReconciliationItem> findLedgerTransactionsAfterId(UUID afterIdExclusive, int limit) {
        return ledgerQueries.findTransactionPage(afterIdExclusive, page(limit));
    }

    @Override
    public List<LedgerTransactionReconciliationItem> findLedgerTransactionsByReferences(
            Collection<LedgerTransactionLookupKey> references
    ) {
        if (references == null || references.isEmpty()) {
            return List.of();
        }
        Set<LedgerTransactionLookupKey> requested = Set.copyOf(references);
        List<LedgerTransactionReconciliationItem> candidates = ledgerQueries
                .findTransactionsByReferenceCandidates(
                        values(requested, LedgerTransactionLookupKey::transactionType),
                        values(requested, LedgerTransactionLookupKey::referenceType),
                        values(requested, LedgerTransactionLookupKey::referenceId)
                );
        return candidates.stream()
                .filter(item -> requested.contains(new LedgerTransactionLookupKey(
                        item.transactionType(),
                        item.referenceType(),
                        item.referenceId()
                )))
                .toList();
    }

    @Override
    public List<LedgerEntryReconciliationItem> findLedgerEntriesByTransactionIds(Collection<UUID> transactionIds) {
        if (transactionIds == null || transactionIds.isEmpty()) {
            return List.of();
        }
        return ledgerQueries.findEntriesByTransactionIds(List.copyOf(transactionIds));
    }

    private PageRequest page(int limit) {
        return PageRequest.of(0, Math.max(1, limit));
    }

    private <T, R> List<R> values(Collection<T> source, Function<T, R> extractor) {
        return source.stream()
                .map(extractor)
                .distinct()
                .toList();
    }

    private Set<ProviderReconciliationReference> ledgerSafeSet(
            List<ProviderReconciliationReference> candidates,
            Set<ProviderReconciliationReference> requested
    ) {
        return candidates.stream()
                .filter(requested::contains)
                .collect(Collectors.toSet());
    }
}
