package com.paynest.transfer.dto;

import com.paynest.transfer.model.Transfer;
import com.paynest.transfer.model.TransferStatus;
import com.paynest.wallet.model.Deposit;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record WalletHistoryEntry(
        UUID id,
        String type,
        String amount,
        Instant createdAt,
        Direction direction,
        Long counterpartyWalletId,
        TransferStatus status) {

    // counterpartyWalletId and status are null for deposits by design.
    public enum Direction {
        IN,
        OUT
    }

    public static WalletHistoryEntry from(
            Transfer transfer,
            Long viewerWalletId) {

        boolean sent = Objects.equals(
                transfer.getSenderWalletId(),
                viewerWalletId);

        return new WalletHistoryEntry(
                transfer.getId(),
                "TRANSFER",
                transfer.getAmount().toPlainString(),
                transfer.getCreatedAt(),
                sent ? Direction.OUT : Direction.IN,
                sent
                        ? transfer.getReceiverWalletId()
                        : transfer.getSenderWalletId(),
                transfer.getStatus());
    }

    public static WalletHistoryEntry from(Deposit deposit) {
        return new WalletHistoryEntry(
                deposit.getId(),
                "DEPOSIT",
                deposit.getAmount().toPlainString(),
                deposit.getCreatedAt(),
                Direction.IN,
                null,
                null);
    }
}
