package com.paynest.wallet.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.ToString;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "deposits")
@Getter
@ToString
public class Deposit {

    @Id
    @Column(name = "id")
    private UUID id;

    @Column(name = "wallet_id", nullable = false, updatable = false)
    private Long walletId;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(
            name = "created_at",
            nullable = false,
            insertable = false,
            updatable = false)
    private Instant createdAt;

    protected Deposit() {
    }

    public Deposit(Long walletId, BigDecimal amount) {
        if (amount == null) {
            throw new IllegalArgumentException("Amount cannot be null");
        }

        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }

        this.id = UUID.randomUUID();
        this.walletId = walletId;
        this.amount = amount;
    }
}
