-- ===========================================================================
--  BUG-001, STEP 1 — V11: the `deposits` table.
--
--  THIS FILE HOLDS SUB-STEPS 1(i) AND 1(ii).
--
--  WHY A NEW TABLE AND NOT A ROW IN `transfers`
--  --------------------------------------------
--  V8 declares BOTH parties NOT NULL:
--
--      sender_wallet_id   BIGINT NOT NULL REFERENCES wallets(id),
--      receiver_wallet_id BIGINT NOT NULL REFERENCES wallets(id),
--
--  A deposit has no sender. Three ways to force it into that table, all bad:
--
--    - sender = receiver = your own wallet. This is EXACTLY the row
--      SelfTransferException exists to forbid. Worse, the history query
--      matches on (sender = :id OR receiver = :id), so a self-row satisfies
--      both sides of the OR and the page count would be wrong in a way no
--      current test checks.
--    - drop the NOT NULL. Weakens a constraint protecting every real
--      transfer, forever, to record something that is not a transfer.
--    - a `type` column. The table then means two different things and every
--      query has to remember which.
--
--  So: deposits get their own table. `transfers` keeps its invariant — a
--  transfer is between two distinct parties, both known.
--
--
--  ORDER OF WORK FOR THE WHOLE FIX
--  -------------------------------
--    1(i)    THIS FILE                  CREATE TABLE deposits
--    1(ii)   THIS FILE                  COMMENT ON TABLE/COLUMN
--    1(iii)  Deposit.java               the entity
--    1(iv)   SpringDataDepositRepository.java   the Spring Data interface
--    1(v)    DepositRepository.java     the port
--    1(vi)   JpaDepositRepository.java  the adapter
--    1(vii)  WalletService.java         deposit() saves a Deposit row
--    1(viii) WalletHistoryEntry.java    the merged-row type
--    1(ix)   TransferResponse.java      ⚠️ the latent direction bug
--    1(x)    TransferService.java       the merge + paging
--    1(xi)   TransferController.java    return the merged page
--
--  ⚠️ BEFORE YOU START: running the test suite APPLIES migrations to
--  paynest_test. Once this file has run, editing it — even adding a comment —
--  changes its checksum and every IT fails on validation. Get the SQL right
--  before the first `./mvnw test`, or you are into `flyway:repair`.
--
--
--  1(i) — CREATE TABLE deposits
--  ----------------------------
--  Columns, and why each one:
--
--    id            UUID PRIMARY KEY
--                  Match `transfers`. Generated in Java, not by the database,
--                  the same way Transfer does it.
--
--    wallet_id     BIGINT NOT NULL REFERENCES wallets(id)
--                  The wallet credited. One party, not two — that is the
--                  whole point of this table.
--
--    amount        NUMERIC(19, 4) NOT NULL
--                  Same precision and scale as transfers.amount. A different
--                  scale here would make the merged history inconsistent:
--                  10.25 in one table and 10.2500 in the other.
--
--    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
--                  DEFAULT now() matters — Transfer maps createdAt with
--                  insertable = false and lets the database fill it. Do the
--                  same here so both tables order on the same clock.
--
--  Add a CHECK that amount > 0, mirroring chk_transfers_amount_positive.
--  Name it chk_deposits_amount_positive.
--
--  ⚠️ No `status` column. A transfer has a lifecycle because it can fail
--  mid-flight; this deposit credits the balance in the same transaction that
--  writes the row, so it either both happened or neither did. Adding a status
--  column would mean inventing states that cannot occur. If deposits ever get
--  an external funding rail, THAT is when PENDING becomes real.
--
CREATE TABLE deposits (
                          id UUID PRIMARY KEY,
                          wallet_id BIGINT NOT NULL REFERENCES wallets(id),
                          amount NUMERIC(19, 4) NOT NULL,
                          created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                          CONSTRAINT chk_deposits_amount_positive CHECK (amount > 0)
);

CREATE INDEX idx_deposits_wallet_id
    ON deposits (wallet_id, created_at DESC);
--
--  1(ii) — THE INDEX AND THE COMMENTS
--  ----------------------------------
--  One index:
--
--      CREATE INDEX idx_deposits_wallet_id
--          ON deposits (wallet_id, created_at DESC);
--
--  Copy the shape of idx_transfers_sender_wallet_id deliberately. The merged
--  history reads both tables newest-first by wallet, so both need the same
--  (wallet, created_at DESC) access path or the merge is only half-indexed.
--
--  ⚠️ An EXPLAIN here proves nothing yet — the table is empty, and at three
--  rows Postgres will seq-scan whatever you build. Do not "verify" the index
--  by running EXPLAIN on an empty table and reading the plan as approval.
--
--  Then COMMENT ON TABLE deposits and COMMENT ON COLUMN deposits.wallet_id,
--  in the voice V8 uses. Say what the table is FOR, not what the column is
--  named. Something a reader could not deduce from the DDL — for the table,
--  that a deposit is a credit with no counterparty and therefore cannot live
--  in `transfers`.
--

COMMENT ON TABLE deposits IS
    'Credits to a wallet with no counterparty; stored separately because they are not transfers.';

COMMENT ON COLUMN deposits.wallet_id IS
    'The wallet receiving this deposit.';
--
--  1(v) — VERIFY WITH psql, NOT THE SUITE
--  --------------------------------------
--  Nothing imports this table yet, so a green suite would say nothing. After
--  the migration applies, check in psql that:
--    - the table exists with 4 columns
--    - both CHECK constraints are present
--    - the index exists
--  The numbered commands are in the verification block at the end of the fix.
-- ===========================================================================