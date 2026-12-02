package com.paynest.wallet.service;

import com.paynest.user.model.User;
import com.paynest.user.repository.InMemoryUserRepository;
import com.paynest.user.repository.UserRepository;

import com.paynest.transfer.dto.TransferFilter;

import com.paynest.wallet.exception.WalletFrozenException;
import com.paynest.wallet.exception.WalletNotFoundException;
import com.paynest.wallet.model.Wallet;
import com.paynest.wallet.model.WalletStatus;
import com.paynest.wallet.repository.DepositRepository;
import com.paynest.wallet.repository.InMemoryDepositRepository;
import com.paynest.wallet.repository.InMemoryWalletRepository;
import com.paynest.wallet.repository.WalletRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WalletServiceTest {

    private UserRepository users;
    private WalletRepository wallets;
    private DepositRepository deposits;
    private WalletService service;

    @BeforeEach
    void setUp() {
        users = new InMemoryUserRepository();
        wallets = new InMemoryWalletRepository();
        deposits = new InMemoryDepositRepository();
        service = new WalletService(
                wallets, users, event -> {}, deposits);
    }

    private Wallet walletFor(String email) {
        User user = users.save(
                new User("Anishom", "Frost", email, "Pass1234#"));

        return wallets.save(new Wallet(user));
    }

    @Test
    void depositOnAFrozenWalletIsRejected() {
        String email = "frozen@example.com";
        Wallet wallet = walletFor(email);

        service.updateStatus(email, WalletStatus.FROZEN);

        assertThrows(
                WalletFrozenException.class,
                () -> service.deposit(email, new BigDecimal("50.00")));

        assertEquals(
                0,
                wallet.getBalance().compareTo(BigDecimal.ZERO));
    }

    @Test
    void depositIncreasesTheBalance() {
        String email = "deposit@example.com";
        walletFor(email);

        Wallet deposited = service.deposit(email, new BigDecimal("50.00"));

        assertEquals(
                0,
                deposited.getBalance().compareTo(new BigDecimal("50.00")));
    }

    @Test
    void depositWritesADepositRow() {
        String email = "deposit-row@example.com";
        Wallet wallet = walletFor(email);

        service.deposit(email, new BigDecimal("50.00"));

        var rows = deposits.findByWalletId(
                wallet.getId(),
                new TransferFilter(null, null, null, null, null),
                10);

        assertEquals(1, rows.size());
        assertEquals(
                0,
                rows.getFirst().getAmount().compareTo(
                        new BigDecimal("50.00")));
    }

    @Test
    void depositOnAMissingWalletThrowsWalletNotFound() {
        String email = "missing-wallet@example.com";

        users.save(new User("Anishom", "Frost", email, "Pass1234#"));

        assertThrows(
                WalletNotFoundException.class,
                () -> service.deposit(email, new BigDecimal("50.00")));
    }

    @Test
    void closedWalletCannotBeReactivated() {
        String email = "closed@example.com";
        walletFor(email);

        service.updateStatus(email, WalletStatus.CLOSED);

        assertThrows(
                WalletFrozenException.class,
                () -> service.updateStatus(email, WalletStatus.ACTIVE));
    }
}
