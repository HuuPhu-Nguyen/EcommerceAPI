package com.phu.ecommerceapi.reconciliation.infrastructure;

import com.phu.ecommerceapi.ledger.domain.LedgerTransactionType;
import com.phu.ecommerceapi.ledger.infrastructure.LedgerTransactionRecord;
import com.phu.ecommerceapi.reconciliation.application.LedgerEntryReconciliationItem;
import com.phu.ecommerceapi.reconciliation.application.LedgerTransactionReconciliationItem;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

/**
 * What reconciliation reads from the ledger: transactions and their entries. The queries live here, so the ledger
 * does not depend on reconciliation.
 */
interface LedgerReconciliationRepository extends Repository<LedgerTransactionRecord, UUID> {

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.LedgerTransactionReconciliationItem(
                ledgerTransaction.id,
                ledgerTransaction.transactionType,
                ledgerTransaction.referenceType,
                ledgerTransaction.referenceId
            )
            from LedgerTransactionRecord ledgerTransaction
            where (:afterIdExclusive is null or ledgerTransaction.id > :afterIdExclusive)
            order by ledgerTransaction.id asc
            """)
    List<LedgerTransactionReconciliationItem> findTransactionPage(
            @Param("afterIdExclusive") UUID afterIdExclusive,
            Pageable pageable
    );

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.LedgerTransactionReconciliationItem(
                ledgerTransaction.id,
                ledgerTransaction.transactionType,
                ledgerTransaction.referenceType,
                ledgerTransaction.referenceId
            )
            from LedgerTransactionRecord ledgerTransaction
            where ledgerTransaction.transactionType in :transactionTypes
              and ledgerTransaction.referenceType in :referenceTypes
              and ledgerTransaction.referenceId in :referenceIds
            """)
    List<LedgerTransactionReconciliationItem> findTransactionsByReferenceCandidates(
            @Param("transactionTypes") List<LedgerTransactionType> transactionTypes,
            @Param("referenceTypes") List<String> referenceTypes,
            @Param("referenceIds") List<String> referenceIds
    );

    @Query("""
            select new com.phu.ecommerceapi.reconciliation.application.LedgerEntryReconciliationItem(
                ledgerTransaction.id,
                entry.direction,
                entry.amount,
                entry.currency,
                account.code
            )
            from LedgerEntryRecord entry
            join entry.transaction ledgerTransaction
            join entry.account account
            where ledgerTransaction.id in :transactionIds
            """)
    List<LedgerEntryReconciliationItem> findEntriesByTransactionIds(
            @Param("transactionIds") List<UUID> transactionIds
    );
}
