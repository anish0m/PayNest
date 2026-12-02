package com.paynest.wallet.repository;

import com.paynest.transfer.dto.TransferFilter;
import com.paynest.wallet.model.Deposit;

import java.util.List;

public interface DepositRepository {

    Deposit save(Deposit deposit);

    List<Deposit> findByWalletId(
            Long walletId,
            TransferFilter filter,
            int limit);

    long countByWalletId(
            Long walletId,
            TransferFilter filter);
}
