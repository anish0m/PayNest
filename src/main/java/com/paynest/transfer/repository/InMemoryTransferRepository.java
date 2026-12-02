package com.paynest.transfer.repository;

import com.paynest.transfer.model.Transfer;
import com.paynest.transfer.dto.TransferFilter;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.lang.reflect.Field;

import java.time.Instant;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Repository
@Profile("test")
public class InMemoryTransferRepository implements TransferRepository {

    private final Map<UUID, Transfer> transfersById = new ConcurrentHashMap<>();

    private static final Comparator<Transfer> CREATED_AT_DESC =
            Comparator.comparing(
                    Transfer::getCreatedAt,
                    Comparator.nullsLast(Comparator.reverseOrder()));

    @Override
    public Transfer save(Transfer transfer) {
        if (transfer.getCreatedAt() == null) {
            assignCreatedAt(transfer, Instant.now());
        }

        transfersById.put(transfer.getId(), transfer);
        return transfer;
    }

    private void assignCreatedAt(
            Transfer transfer,
            Instant createdAt) {

        try {
            Field field = Transfer.class.getDeclaredField("createdAt");
            field.setAccessible(true);
            field.set(transfer, createdAt);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "Could not assign transfer createdAt", e);
        }
    }

    @Override
    public Optional<Transfer> findById(UUID id) {
        return Optional.ofNullable(transfersById.get(id));
    }

    @Override
    public Page<Transfer> findByWalletId(
            Long walletId,
            TransferFilter filter,
            Pageable pageable) {

        List<Transfer> matchingTransfers = transfersById.values().stream()
                .filter(transfer -> Objects.equals(
                        transfer.getSenderWalletId(), walletId)
                        || Objects.equals(
                        transfer.getReceiverWalletId(), walletId))
                .filter(transfer -> filter.status() == null
                        || transfer.getStatus() == filter.status())
                .filter(transfer -> filter.from() == null
                        || (transfer.getCreatedAt() != null
                        && !transfer.getCreatedAt().isBefore(filter.from())))
                .filter(transfer -> filter.to() == null
                        || (transfer.getCreatedAt() != null
                        && transfer.getCreatedAt().isBefore(filter.to())))
                .filter(transfer -> filter.minAmount() == null
                        || transfer.getAmount().compareTo(
                        filter.minAmount()) >= 0)
                .filter(transfer -> filter.maxAmount() == null
                        || transfer.getAmount().compareTo(
                        filter.maxAmount()) <= 0)
                .sorted(CREATED_AT_DESC)
                .toList();

        int total = matchingTransfers.size();

        long offset = Math.min(pageable.getOffset(), total);
        int start = (int) offset;
        int end = (int) Math.min(
                offset + pageable.getPageSize(),
                total);

        List<Transfer> pageOfRows =
                matchingTransfers.subList(start, end);

        return new PageImpl<>(pageOfRows, pageable, total);
    }

}
