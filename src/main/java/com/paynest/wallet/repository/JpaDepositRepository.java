package com.paynest.wallet.repository;

import com.paynest.transfer.dto.TransferFilter;
import com.paynest.wallet.model.Deposit;

import jakarta.persistence.EntityManager;

import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
@Profile({"jpa", "jdbc"})
public class JpaDepositRepository implements DepositRepository {

    private final SpringDataDepositRepository deposits;
    private final EntityManager entityManager;

    public JpaDepositRepository(
            SpringDataDepositRepository deposits,
            EntityManager entityManager) {
        this.deposits = deposits;
        this.entityManager = entityManager;
    }

    @Override
    @Transactional
    public Deposit save(Deposit deposit) {
        Deposit saved = deposits.save(deposit);

        deposits.flush();
        entityManager.refresh(saved);

        return saved;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Deposit> findByWalletId(
            Long walletId,
            TransferFilter filter,
            int limit) {

        return deposits.findByWalletId(
                walletId,
                filter.from(),
                filter.to(),
                filter.minAmount(),
                filter.maxAmount(),
                PageRequest.of(0, limit));
    }

    @Override
    @Transactional(readOnly = true)
    public long countByWalletId(
            Long walletId,
            TransferFilter filter) {

        return deposits.countByWalletId(
                walletId,
                filter.from(),
                filter.to(),
                filter.minAmount(),
                filter.maxAmount());
    }
}
