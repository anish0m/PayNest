package com.paynest.transfer.controller;

import com.paynest.idempotency.service.IdempotencyService;

import com.paynest.transfer.dto.TransferFilter;
import com.paynest.transfer.dto.TransferRequest;
import com.paynest.transfer.dto.TransferResponse;
import com.paynest.transfer.dto.WalletHistoryEntry;
import com.paynest.transfer.service.TransferService;

import com.paynest.wallet.service.WalletService;

import jakarta.validation.Valid;

import java.security.Principal;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/transfers")
public class TransferController {

    private final TransferService transfers;
    private final WalletService wallets;
    private final IdempotencyService idempotency;

    public TransferController(
            TransferService transfers,
            WalletService wallets,
            IdempotencyService idempotency) {
        this.transfers = transfers;
        this.wallets = wallets;
        this.idempotency = idempotency;
    }

    @PostMapping
    public TransferResponse create(
            Principal principal,
            @RequestHeader(
                    value = "Idempotency-Key",
                    required = false) String idempotencyKey,
            @Valid @RequestBody TransferRequest request) {

        if (idempotencyKey == null) {
            var senderWallet = wallets.getByEmail(principal.getName());

            var transfer = transfers.transfer(
                    senderWallet.getId(),
                    request.receiverWalletId(),
                    request.amount());

            return TransferResponse.from(transfer, senderWallet.getId());
        }

        var senderWallet = wallets.getByEmail(principal.getName());
        String scope = "transfer:" + senderWallet.getId();

        String fingerprint = idempotency.fingerprint(
                senderWallet.getId(),
                request.receiverWalletId(),
                request.amount());

        var existing = idempotency.begin(
                scope,
                idempotencyKey,
                fingerprint);

        if (existing.isPresent()) {
            var transfer = transfers.findById(
                    existing.get().transferId(),
                    principal.getName());

            return TransferResponse.from(transfer, senderWallet.getId());
        }

        try {
            var transfer = transfers.transfer(
                    senderWallet.getId(),
                    request.receiverWalletId(),
                    request.amount());

            idempotency.succeed(
                    scope,
                    idempotencyKey,
                    transfer.getId());

            return TransferResponse.from(transfer, senderWallet.getId());
        } catch (RuntimeException e) {
            idempotency.fail(scope, idempotencyKey);
            throw e;
        }
    }

    @GetMapping("/wallets/{walletId}")
    public Page<WalletHistoryEntry> history(
            Principal principal,
            @PathVariable Long walletId,
            @Valid TransferFilter filter,
            @PageableDefault(size = 20) Pageable pageable) {

        // History is always newest-first; caller-provided sort is ignored.
        // The service applies createdAt DESC with an ID tie-break across
        // both transfers and deposits.
        return transfers.history(
                walletId, principal.getName(), filter, pageable);
    }

    /*
     * Observed on the wire, 2026-11-10:
     * - insufficient funds -> 409 Conflict
     * - self-transfer -> 422 Unprocessable Entity
     * - unknown receiver or history wallet -> 404 Not Found
     * - no Authorization header -> 401 Unauthorized
     * - amount 0.00 -> 400 Bad Request
     * - existing wallet not owned by the caller -> 403 Forbidden
     *
     * History checks whether the wallet exists before checking ownership:
     * an unknown wallet returns 404, so unknown beats not-yours (403).
     */

    @GetMapping("/{transferId}")
    public TransferResponse details(
            Principal principal,
            @PathVariable UUID transferId) {

        var viewerWallet = wallets.getByEmail(principal.getName());

        return TransferResponse.from(
                transfers.findById(transferId, principal.getName()),
                viewerWallet.getId());
    }
}

/*
 * ===========================================================================
 *  BUG-001, SUB-STEP 1(xi) — the controller side of the merge.
 *
 *  Do this in the SAME editing session as 1(x). The service signature
 *  change and this one are a single compile unit; apply one without the
 *  other and the build breaks in a way that blames the wrong file.
 *
 *  history() at line 106 currently returns Page<TransferResponse> and maps
 *  each row itself:
 *
 *      .map(transfer -> TransferResponse.from(transfer, walletId));
 *
 *  After 1(x) the service returns Page<WalletHistoryEntry>, already mapped,
 *  because only the service can see both tables. So:
 *
 *    - change the return type to Page<WalletHistoryEntry>
 *    - DELETE the .map(...) call — do not try to map an already-mapped page
 *    - keep every parameter, annotation and default exactly as they are,
 *      including @PageableDefault(size = 20) and @Valid TransferFilter
 *
 *  The two comments above the return are still true (history() verifies
 *  ownership; caller-provided sort is ignored). Keep them.
 *
 *  ⚠️ The sort really is ignored, and now it matters more: the merge in
 *  1(x) imposes createdAt DESC plus a tie-break. A caller passing
 *  ?sort=amount,asc gets newest-first anyway. That was already true and is
 *  now structural. Say so in the comment.
 *
 *
 *  ⚠️ THE WIRE SHAPE CHANGES — THIS IS A BREAKING CHANGE
 *  -----------------------------------------------------
 *  Every object in `content` gains `type`, loses `senderWalletId` and
 *  `receiverWalletId` in favour of `counterpartyWalletId`, and may carry a
 *  null `status`.
 *
 *  The frontend on `bug-fix` reads this endpoint. It will need updating,
 *  and that is Cloud CC's work, not yours — but the user has to know the
 *  contract moved before they pull. Flag it when you report the fix.
 *
 *  Keep the observed-on-the-wire comment block below accurate: re-check
 *  whether every status code it lists still holds after the change. The
 *  404/403 ordering is the one most likely to shift, because 1(x) keeps
 *  both guards but a careless edit could reorder them.
 *
 *
 *  ⚠️ details() at the bottom is UNCHANGED. It returns a single
 *  TransferResponse for one transfer id. Leave it alone — the merged type
 *  is for the list endpoint only, and changing details() would break the
 *  one place TransferResponse is still the right answer.
 * ===========================================================================
 */
