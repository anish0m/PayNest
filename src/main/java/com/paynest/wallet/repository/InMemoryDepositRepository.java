package com.paynest.wallet.repository;

import com.paynest.transfer.dto.TransferFilter;
import com.paynest.wallet.model.Deposit;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

@Repository
@Profile("test")
public class InMemoryDepositRepository implements DepositRepository {

    private final Map<UUID, Deposit> depositsById =
            new ConcurrentHashMap<>();

    private static final Comparator<Deposit> CREATED_AT_DESC =
            Comparator.comparing(
                    Deposit::getCreatedAt,
                    Comparator.nullsLast(Comparator.reverseOrder()));

    @Override
    public Deposit save(Deposit deposit) {
        assignCreatedAt(deposit, Instant.now());
        depositsById.put(deposit.getId(), deposit);
        return deposit;
    }

    @Override
    public List<Deposit> findByWalletId(
            Long walletId,
            TransferFilter filter,
            int limit) {

        return depositsById.values().stream()
                .filter(matches(walletId, filter))
                .sorted(CREATED_AT_DESC)
                .limit(limit)
                .toList();
    }

    @Override
    public long countByWalletId(
            Long walletId,
            TransferFilter filter) {

        return depositsById.values().stream()
                .filter(matches(walletId, filter))
                .count();
    }

    private Predicate<Deposit> matches(
            Long walletId,
            TransferFilter filter) {

        return deposit -> Objects.equals(
                deposit.getWalletId(), walletId)
                && (filter == null || filter.from() == null
                || !deposit.getCreatedAt().isBefore(filter.from()))
                && (filter == null || filter.to() == null
                || deposit.getCreatedAt().isBefore(filter.to()))
                && (filter == null || filter.minAmount() == null
                || deposit.getAmount().compareTo(
                filter.minAmount()) >= 0)
                && (filter == null || filter.maxAmount() == null
                || deposit.getAmount().compareTo(
                filter.maxAmount()) <= 0);
    }

    private void assignCreatedAt(
            Deposit deposit,
            Instant createdAt) {

        try {
            Field field = Deposit.class.getDeclaredField("createdAt");
            field.setAccessible(true);
            field.set(deposit, createdAt);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "Could not assign deposit createdAt", e);
        }
    }
}
