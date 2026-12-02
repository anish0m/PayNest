package com.paynest.wallet.repository;

import com.paynest.wallet.model.Deposit;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface SpringDataDepositRepository
        extends JpaRepository<Deposit, UUID> {

    @Query("""
       SELECT d
       FROM Deposit d
       WHERE d.walletId = :walletId
         AND (CAST(:from AS timestamp) IS NULL OR d.createdAt >= :from)
         AND (CAST(:to AS timestamp) IS NULL OR d.createdAt < :to)
         AND (CAST(:minAmount AS big_decimal) IS NULL OR d.amount >= :minAmount)
         AND (CAST(:maxAmount AS big_decimal) IS NULL OR d.amount <= :maxAmount)
       ORDER BY d.createdAt DESC
       """)
    List<Deposit> findByWalletId(
            @Param("walletId") Long walletId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("minAmount") BigDecimal minAmount,
            @Param("maxAmount") BigDecimal maxAmount,
            Pageable pageable);

    @Query("""
       SELECT COUNT(d)
       FROM Deposit d
       WHERE d.walletId = :walletId
         AND (CAST(:from AS timestamp) IS NULL OR d.createdAt >= :from)
         AND (CAST(:to AS timestamp) IS NULL OR d.createdAt < :to)
         AND (CAST(:minAmount AS big_decimal) IS NULL OR d.amount >= :minAmount)
         AND (CAST(:maxAmount AS big_decimal) IS NULL OR d.amount <= :maxAmount)
       """)
    long countByWalletId(
            @Param("walletId") Long walletId,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("minAmount") BigDecimal minAmount,
            @Param("maxAmount") BigDecimal maxAmount);
}
