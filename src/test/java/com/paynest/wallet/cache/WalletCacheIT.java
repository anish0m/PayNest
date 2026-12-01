package com.paynest.wallet.cache;

import com.paynest.config.CacheConfig;

import com.paynest.transfer.service.TransferService;

import com.paynest.user.model.User;
import com.paynest.user.repository.UserRepository;

import com.paynest.wallet.dto.WalletResponse;
import com.paynest.wallet.model.Wallet;
import com.paynest.wallet.model.WalletStatus;
import com.paynest.wallet.repository.JpaWalletRepository;
import com.paynest.wallet.repository.SpringDataWalletRepository;
import com.paynest.wallet.repository.WalletRepository;
import com.paynest.wallet.service.WalletService;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.ToLongFunction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.cache.CacheStatistics;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

//  ════════════════════════════════════════════════════════════════════════
//  DAY-12 · STEP 9 — WalletCacheIT: the tests that can see the cache
//  ════════════════════════════════════════════════════════════════════════
//
//  Day-12's governing rule has been: deleting this entire Redis instance must
//  make the app SLOW, never WRONG. Step 9 is where that rule presents its
//  bill.
//
//  Because the cache may never change an answer, NO ASSERTION ON A RETURNED
//  VALUE CAN OBSERVE THE CACHE. You proved this twice already without
//  meaning to: the 124 tests were green with @Cacheable commented out
//  (step 5) and green again with it live. A suite that passes in both states
//  is not testing caching — it is testing that caching is invisible, which is
//  a different (and already-satisfied) claim.
//
//  So every assertion in this file is a COUNT: gets, hits, misses, deletes.
//  Same discipline as Day-04 counting SQL statements and Day-10 counting
//  debits. When correctness is invariant, you measure WORK.
//
//  This is why step 8 existed. A RedisCache defaults to
//  CacheStatisticsCollector.none(), whose inc* methods are empty bodies, so
//  getHits() returns 0 forever on a perfectly healthy cache — a zero from an
//  uninstrumented cache and a zero from a dead cache are the same zero.
//  .enableStatistics() is what makes the numbers below mean anything.
//
//  ── 9(i) ANNOTATIONS ────────────────────────────────────────────────────
//
//  @SpringBootTest
//  @ActiveProfiles({"jpa", "cache-it"})
//  @Import(WalletCacheIT.ConflictOnceConfig.class)
//
//  🔴 TWO PROFILES, AND "cache-it" ALONE WILL NOT WORK. I tried exactly that
//  in step 8 and the context died with:
//
//      No qualifying bean of type 'com.paynest.user.repository.UserRepository'
//
//  reported against JwtAuthenticationFilter — naming neither caching, nor
//  profiles, nor the file I had just added. The cause: every repository
//  implementation in this project names a profile positively (InMemory* →
//  "test", JdbcUserRepository → "jdbc", JpaUserRepository → "jpa",
//  JpaWalletRepository/JpaTransferRepository → {"jpa","jdbc"}). "cache-it"
//  matches none of them, so ZERO candidates are eligible. A new profile name
//  inherits nothing; it silently deselects every gated bean.
//
//  One profile SELECTS IMPLEMENTATIONS, the other SUPPLIES PROPERTIES. All
//  six existing ITs pair them this way; application-cache-it.properties is
//  the second half only.
//
//  🔴 AND **NOT** @Transactional. Two independent reasons, either sufficient:
//
//    1. The same reason TransferServiceIT and TransferConcurrencyIT omit it —
//       the service's REQUIRED propagation would join the test's transaction,
//       so nothing would ever commit.
//    2. The one that is new today, and the more absolute: WalletCacheEvictor
//       listens at @TransactionalEventListener(AFTER_COMMIT). If the test
//       owns the transaction and rolls it back, THAT PHASE NEVER ARRIVES.
//       Every eviction assertion below would read 0 deletes — and would read
//       0 whether the evictor works or is deleted. @Transactional here does
//       not weaken these tests, it makes the bug inexpressible.
//
//  Because it commits: @BeforeEach AND @AfterEach must both call a
//  deleteAllRows(). Copy the TransferServiceIT pattern (DELETE transfers,
//  then wallets, then users — children before parents, or the FKs refuse).
//
@SpringBootTest
@ActiveProfiles({"jpa", "cache-it"})
@Import(WalletCacheIT.ConflictOnceConfig.class)
class WalletCacheIT {
    //
//  ── 9(ii) FIELDS AND THE CACHE HANDLE ───────────────────────────────────
//
//  @Autowired: WalletService wallets (the @Cacheable surface),
//  TransferService transfers, SpringDataWalletRepository walletRows,
//  UserRepository users, JdbcClient jdbc, CacheManager cacheManager.
//
//  You need the statistics, and CacheManager#getCache returns the Cache
//  interface, which has no getStatistics(). So cast once in a helper:
//
//      private RedisCache walletCache() { ... cast the lookup of
//                                         CacheConfig.WALLET_BALANCE ... }
//      private CacheStatistics stats()  { ... }
//
//  ⚠️ The cast is a load-bearing assertion in disguise. If profile wiring
//  ever hands you a ConcurrentMapCache (the fallback when Redis auto-config
//  backs off), this throws ClassCastException rather than quietly counting
//  nothing. Let it throw — that is the failure you want.
//
    @Autowired
    private WalletService wallets;

    @Autowired
    private TransferService transfers;

    @Autowired
    private SpringDataWalletRepository walletRows;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private CacheManager cacheManager;

    private RedisCache walletCache() {
        return (RedisCache) Objects.requireNonNull(
                cacheManager.getCache(CacheConfig.WALLET_BALANCE));
    }

    private CacheStatistics stats() {
        return walletCache().getStatistics();
    }

    private void awaitStat(
            String what,
            long expected,
            ToLongFunction<CacheStatistics> read) {
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        long actual;
        do {
            actual = read.applyAsLong(stats());
            if (actual == expected) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(
                        what + " interrupted; last observed " + actual, exception);
            }
        } while (System.nanoTime() < deadline);

        assertEquals(expected, actual, what + " timed out; last observed " + actual);
    }

    private void awaitDeletesSettled() {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        long stableFor = Duration.ofSeconds(1).toNanos();
        long last = stats().getDeletes();
        long lastChange = System.nanoTime();

        while (System.nanoTime() < deadline) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(
                        "Cache delete statistics settling interrupted; last observed "
                                + last,
                        exception);
            }

            long current = stats().getDeletes();
            if (current != last) {
                last = current;
                lastChange = System.nanoTime();
            } else if (System.nanoTime() - lastChange >= stableFor) {
                return;
            }
        }

        throw new AssertionError(
                "Cache delete statistics did not settle; last observed " + last);
    }
//
//  ── 9(iii) THE @BeforeEach RESET — read this before writing any number ──
//
//  Statistics are CUMULATIVE PER CACHE INSTANCE, and the cache manager is a
//  singleton living in a context Spring CACHES AND REUSES ACROSS TEST
//  CLASSES. So counters arrive carrying whatever earlier tests did, and
//  JUnit does not guarantee method order.
//
//  Therefore @BeforeEach must do BOTH, in this order:
//
//      1. walletCache().clear()              — drop the KEYS
//      2. walletCache().clearStatistics()    — zero the COUNTERS
//
//  Two different things. clear() with no clearStatistics() leaves counters
//  from previous tests. clearStatistics() with no clear() zeroes the
//  counters but leaves a warm key, so a test expecting a MISS reads a HIT.
//  Get the order wrong and clear() itself may register a delete.
//
//  This is the [[a-mutation-needs-a-baseline-not-an-absolute]] lesson applied
//  before the fact: these are absolute expected numbers (1, 2, 0), so they
//  are only legible from a known-zero baseline. Establish it, don't assume it.
//
//  ⚠️ clear() wipes keys under the "paynest:" prefix in Redis DB 0 — the
//  same DB your dev app on :8090 uses. Running this suite cold-starts that
//  app's cache. Acceptable (slow, not wrong — the governing rule again), but
//  know that you are doing it. Giving the suite its own Redis database is a
//  real option; decide it deliberately rather than by accident.
//
    private void deleteAllRows() {
        jdbc.sql("DELETE FROM transfers").update();
        jdbc.sql("DELETE FROM wallets").update();
        jdbc.sql("DELETE FROM users").update();
    }

    @BeforeEach
    void clean() {
        deleteAllRows();
        walletCache().clearStatistics();
        walletCache().clear();
        awaitDeletesSettled();
        walletCache().clearStatistics();
        awaitStat("baseline deletes", 0, CacheStatistics::getDeletes);
    }

    @AfterEach
    void cleanAfterTest() {
        deleteAllRows();
    }

    private Wallet fundedWallet(String email, String amount) {
        User user = users.save(
                new User("Cache", "Test", email, "Pass1234#")
        );

        Wallet wallet = walletRows.saveAndFlush(new Wallet(user));

        jdbc.sql("UPDATE wallets SET balance = ? WHERE id = ?")
                .param(new BigDecimal(amount))
                .param(wallet.getId())
                .update();

        return wallet;
    }
//
//  ── 9(iv) TEST: a cold read MISSES, a second read HITS ──────────────────
//
//  Seed one user+wallet. Call wallets.getBalance(email) TWICE with identical
//  arguments. Then assert on the statistics:
//
//      gets   == 2
//      misses == 1
//      hits   == 1
//      puts   == 1
//
//  Assert ALL FOUR, not just hits. "hits == 1" alone passes if the second
//  call somehow produced a hit on a key the first call never stored; the
//  four together describe one coherent story — one miss, one store, one hit.
//
//  Then assert the two returned WalletResponse values are equal. Not as the
//  caching assertion (you know a value cannot carry that), but as the
//  governing rule's own test: the cache did not change the answer.
//
//  ⚠️ This is the test that would have caught the step-8 trap. With
//  statistics disabled it reads gets=0, misses=0, hits=0 — a cache doing
//  perfect work, reporting nothing. Before trusting a green run here, know
//  that step 8's probe already measured MISSES 1 / GETS 1 on this exact
//  code path, so a zero is an instrument failure, not a cache failure.
//
    @Test
    void coldReadMissesAndSecondReadHits() {
        String email = "cache-cold-read@example.com";
        fundedWallet(email, "0.00");

        WalletResponse first = wallets.getBalance(email);
        WalletResponse second = wallets.getBalance(email);

        assertEquals(first, second);
        awaitStat("cold-read gets", 2, CacheStatistics::getGets);
        awaitStat("cold-read misses", 1, CacheStatistics::getMisses);
        awaitStat("warm-read hits", 1, CacheStatistics::getHits);
        awaitStat("cold-read puts", 1, CacheStatistics::getPuts);
    }
//
//  ── 9(v) TEST: updateStatus evicts (the case carried from step 6) ───────
//
//  Step 6 wrote the evictor and never tested it. An AFTER_COMMIT listener
//  CANNOT FAIL ITS OWN REQUEST — a broken evictor still returns 200 OK — so
//  this gap was invisible by construction.
//
//  Warm the key (one getBalance), then wallets.updateStatus(email, FROZEN),
//  then assert:
//
//      deletes == 1     the evictor ran
//
//  and that a subsequent getBalance is a MISS (misses incremented) — the key
//  really is gone, not merely marked.
//
//  🔴 DO NOT assert this by reading the value back and checking the status
//  changed. That passes with the evictor deleted: getByEmail is not cached,
//  so updateStatus works regardless. The delete count is the only witness.
//
//  Note what this proves beyond "a key was removed": the evictor resolves
//  walletId → getUser().getEmail() to rebuild the key, because @Cacheable
//  keys on EMAIL while the event carries an ID. If that resolution is wrong
//  it evicts the wrong key or throws inside a REQUIRES_NEW transaction, and
//  deletes stays 0.
//
    @Test
    void updateStatusEvictsCachedBalance() {
        String email = "cache-status-update@example.com";
        fundedWallet(email, "0.00");

        wallets.getBalance(email);
        awaitStat("status-update warm read", 1, CacheStatistics::getPuts);
        wallets.updateStatus(email, WalletStatus.FROZEN);

        awaitStat("status-update eviction", 1, CacheStatistics::getDeletes);

        wallets.getBalance(email);
        awaitStat("status-update subsequent miss", 2, CacheStatistics::getMisses);
    }
//
//  ── 9(vi) TEST: a transfer evicts BOTH sides ────────────────────────────
//
//  Fund two wallets (fundedWallet in TransferServiceIT is the pattern — and
//  mind its warning: it funds the row behind Hibernate's back, so use the
//  returned Wallet for its ID only). Warm BOTH keys with two getBalance
//  calls. Confirm the warm state before acting:
//
//      hits/misses consistent with two cold reads, then
//      clearStatistics() so the transfer's numbers stand alone
//
//  Then transfer, and assert:
//
//      deletes == 2
//
//  TransferService publishes two WalletChangedEvents (sender, receiver) at
//  TransferService.java:156-157. Two events, two evictions.
//
//  ⚠️ Why `== 2` and not `>= 2`: a stale sender balance after a transfer is
//  precisely the money bug this whole mechanism exists to prevent, and an
//  over-eviction (say, evicting on every wallet in the system) would also
//  satisfy >= 2 while destroying the cache's value. The exact number is the
//  claim.
//
    @Test
    void transferEvictsBothWalletBalances() {
        String senderEmail = "cache-transfer-sender@example.com";
        String receiverEmail = "cache-transfer-receiver@example.com";
        Wallet sender = fundedWallet(senderEmail, "100.00");
        Wallet receiver = fundedWallet(receiverEmail, "10.00");

        wallets.getBalance(senderEmail);
        wallets.getBalance(receiverEmail);

        awaitStat("transfer warm-read gets", 2, CacheStatistics::getGets);
        awaitStat("transfer warm-read misses", 2, CacheStatistics::getMisses);
        awaitStat("transfer warm-read puts", 2, CacheStatistics::getPuts);

        walletCache().clearStatistics();

        transfers.transfer(
                sender.getId(), receiver.getId(), new BigDecimal("25.00"));

        awaitStat("transfer evictions", 2, CacheStatistics::getDeletes);
    }
//
//  ── 9(vii) TEST: a RETRIED transfer still evicts exactly twice ──────────
//
//  The case that is correct by construction and has never been run. Use
//  @Import(WalletCacheIT.ConflictOnceConfig.class) and
//  ConflictOnceConfig.armConflictOn(receiverId) — the same harness that
//  proved the single-debit property on Day-10.
//
//  Three attempts are possible, each publishing two events. The naive
//  expectation is therefore 6 deletes. Assert:
//
//      deletes == 2
//
//  WHY 2 AND NOT 6, and this is the whole point of the test: the publish
//  calls sit INSIDE attemptTransfer, which is @Transactional(rollbackFor =
//  Exception.class). A failed attempt's events are published into a
//  transaction that rolls back, and AFTER_COMMIT never fires for them. Only
//  the attempt that commits delivers. The retry loop in transfer() is
//  OUTSIDE that boundary, so it cannot leak evictions.
//
//  Had the publishes been moved up into transfer() — outside the transaction
//  — this test would read 6, and the eviction would fire for debits that
//  never happened. That is a real refactor someone could make for
//  plausible-looking reasons, and this count is the only thing standing in
//  front of it.
//
//  ⚠️ A conflict must actually have occurred, or this test passes vacuously
//  on the non-retry path and measures nothing. This is Day-10's lesson
//  exactly ([[a-green-test-can-prove-nothing]]: 13/13 green while the
//  injected conflict never fired). Assert the retry happened — the transfer
//  count is 1 and the balances are right, as in
//  retriedTransferDebitsTheSenderOnlyOnce — so "deletes == 2" cannot be
//  satisfied by a single clean attempt.
//
    @Test
    void retriedTransferEvictsOnlyAfterSuccessfulCommit() {
        String senderEmail = "cache-retry-sender@example.com";
        String receiverEmail = "cache-retry-receiver@example.com";
        Wallet sender = fundedWallet(senderEmail, "100.00");
        Wallet receiver = fundedWallet(receiverEmail, "10.00");

        wallets.getBalance(senderEmail);
        wallets.getBalance(receiverEmail);
        awaitStat("retry warm-read puts", 2, CacheStatistics::getPuts);
        walletCache().clearStatistics();

        ConflictOnceConfig.armConflictOn(receiver.getId());

        transfers.transfer(
                sender.getId(), receiver.getId(), new BigDecimal("25.00"));

        // Each of two attempts reads the receiver for update and re-reads it to credit.
        assertEquals(5, ConflictOnceConfig.receiverReadCount());
        awaitStat("retried-transfer evictions", 2, CacheStatistics::getDeletes);

        Integer transferCount = jdbc.sql("SELECT COUNT(*) FROM transfers")
                .query(Integer.class)
                .single();
        BigDecimal senderBalance = jdbc.sql(
                        "SELECT balance FROM wallets WHERE id = ?")
                .param(sender.getId())
                .query(BigDecimal.class)
                .single();
        BigDecimal receiverBalance = jdbc.sql(
                        "SELECT balance FROM wallets WHERE id = ?")
                .param(receiver.getId())
                .query(BigDecimal.class)
                .single();

        assertEquals(1, transferCount);
        assertEquals(0, new BigDecimal("75.00").compareTo(senderBalance));
        assertEquals(0, new BigDecimal("35.00").compareTo(receiverBalance));
    }
//
//  ── 9(viii) MUTATION — because a count can lie about its own cause ──────
//
//  Each of these must go red, and you must check WHICH assertion catches it
//  (a test that fails for the wrong reason has told you nothing):
//
//    (a) Comment out the @CacheEvict/evict line in WalletCacheEvictor.
//        EXPECT: 9(v), 9(vi), 9(vii) fail on their deletes assertion.
//        9(iv) must STAY GREEN — it never evicts. If 9(iv) also fails, the
//        @BeforeEach reset is doing the work, not the evictor.
//
//    (b) Remove .enableStatistics() from CacheConfig.
//        EXPECT: ALL of these fail, reading 0 everywhere. This is the step-8
//        trap, now caught by a test instead of by a throwaway probe.
//
//    (c) In 9(vii), DON'T arm the conflict.
//        EXPECT: the retry-evidence assertions you added per the 9(vii)
//        warning fail. If the test still passes, it was never testing the
//        retry path and (a) above was passing on the plain transfer.
//
//  Restore all three, and read the lines back — an empty `git diff` proves
//  nothing when the file is staged, which is how step 8's diff read clean.
//

    // These tests do not verify cache TTL expiry or Redis-outage behavior
    // through CacheErrorHandler; both remain untested.

    @TestConfiguration
    static class ConflictOnceConfig {

        private static volatile Long receiverId;
        private static final AtomicBoolean conflictPending = new AtomicBoolean();
        private static final AtomicInteger receiverReads = new AtomicInteger();

        static void armConflictOn(Long id) {
            receiverId = id;
            receiverReads.set(0);
            conflictPending.set(true);
        }

        static int receiverReadCount() {
            return receiverReads.get();
        }

        @Bean
        @Primary
        WalletRepository conflictOnceWalletRepository(
                JpaWalletRepository real,
                JdbcClient jdbc) {
            return new WalletRepository() {
                @Override
                public Optional<Wallet> findByUserId(Long userId) {
                    return real.findByUserId(userId);
                }

                @Override
                public Wallet save(Wallet wallet) {
                    return real.save(wallet);
                }

                @Override
                public boolean existsByUserId(Long userId) {
                    return real.existsByUserId(userId);
                }

                @Override
                public int debitIfSufficient(Long walletId, BigDecimal amount) {
                    return real.debitIfSufficient(walletId, amount);
                }

                @Override
                public Optional<Wallet> findById(Long id) {
                    Optional<Wallet> wallet = real.findById(id);
                    if (id.equals(receiverId)
                            && receiverReads.incrementAndGet() % 2 == 0
                            && conflictPending.compareAndSet(true, false)) {
                        jdbc.sql("UPDATE wallets SET version = version + 1 WHERE id = ?")
                                .param(id)
                                .update();
                    }
                    return wallet;
                }

                @Override
                public Optional<Wallet> findByIdForUpdate(Long id) {
                    Optional<Wallet> wallet = real.findByIdForUpdate(id);
                    if (id.equals(receiverId)) {
                        receiverReads.incrementAndGet();
                    }
                    return wallet;
                }
            };
        }
    }
}
//
//  ── 9(x) FIX THE BUILD — my scaffold's error, not yours ─────────────────
//
//  All four tests ran (128) and all four errored, with the same message:
//
//      The type com.paynest.transfer.service.TransferServiceIT is not visible
//      TransferServiceIT cannot be resolved to a type        (×3 more)
//          at com.paynest.wallet.cache.WalletCacheIT.<init>(WalletCacheIT.java:6)
//
//  Nothing in your code is wrong. My 9(i) and 9(vii) told you to reach into
//  another package for a type that is PACKAGE-PRIVATE. Verified, not assumed —
//  TransferServiceIT.java has three barriers, none with a modifier:
//
//      line 49:  class TransferServiceIT {              ← not public
//      line 81:      static class ConflictOnceConfig {  ← not public
//      line 87:          static void armConflictOn(..)  ← not public
//
//  Three barriers is why the compiler printed four distinct complaints for
//  one mistake. And there was no precedent for it in the repo: the two
//  existing @Import uses (TransferServiceIT:48, TransferControllerIT:54) both
//  import a config nested in THEIR OWN class. I invented a cross-package
//  pattern this codebase does not use and shipped it without compiling it.
//
//  THE FIX (your choice: own nested config — no existing file touched, and it
//  matches the pattern both existing ITs already use):
//
//  9(x)(i) — in the @Import on line 102, change the owner from
//      TransferServiceIT to WalletCacheIT. Nested in this class, so visible.
//
//  9(x)(ii) — DELETE the two imports on lines 5-6? No: keep TransferService
//      (line 5, the @Autowired field needs it), delete only line 6,
//      TransferServiceIT. After this fix nothing here references that type.
//
//  9(x)(iii) — add a ConflictOnceConfig nested inside THIS class, below the
//      last @Test and ABOVE this class's closing brace. Copy it from
//      TransferServiceIT.java:81-142 — the @TestConfiguration, the three
//      static fields, armConflictOn, and the @Bean @Primary returning an
//      anonymous WalletRepository that delegates all six methods to the real
//      JpaWalletRepository and bumps the version on the receiver's second
//      findById. Keep your receiverReadCount() accessor (line 381 needs it);
//      it is a genuine improvement on my scaffold, which asked you to infer
//      the retry from balances alone.
//
//      ⚠️ Copy all SIX methods. WalletRepository is a port, and an anonymous
//      class that misses one will not compile — which is the good outcome.
//      Do not re-point the delegate at anything other than JpaWalletRepository.
//
//  9(x)(iv) — the TWO CALL SITES inside retriedTransferEvictsOnlyAfterSuccessfulCommit.
//      I under-specified these; they are the other half of 9(x)(ii), because
//      deleting the import only compiles once nothing refers to the type:
//
//        line 376:  TransferServiceIT.ConflictOnceConfig.armConflictOn(...)
//        line 381:  TransferServiceIT.ConflictOnceConfig.receiverReadCount()
//
//      Drop the `TransferServiceIT.` qualifier from both — the nested class
//      added in 9(x)(iii) is resolved unqualified from inside this class.
//
//  9(x)(v) — fix the two comment references so the file does not describe a
//      pattern that cannot compile: line 65 and line 335 both still say
//      @Import(TransferServiceIT.ConflictOnceConfig.class).
//
//  ⚠️ CHECK 1(H) WILL READ 1, NOT 0, UNTIL THIS SCAFFOLD IS DELETED, and that
//  is my fault, not a defect. The single match is `<init>` in the stack trace
//  I pasted at line 436 above. A placeholder is still impossible in this file;
//  re-run H after deleting the comments and it returns to 0.
//
//  ⚠️ THE FOUR ERRORS ARE UNCHANGED FROM THE PREVIOUS RUN — byte-identical,
//  still at line 6. That is the signal that 9(x) has not been applied yet,
//  not that it was applied and failed. A fix that was real but insufficient
//  would have changed WHICH errors appeared. Compare the error text, not just
//  the count, before concluding a fix did not work.
//
//  🔴 WHY THE 128 FOOLED MY CHECK 2, and this is the part worth keeping:
//  I told you to expect `Tests run: 128` as the pass signal, and you got
//  exactly 128 on a build that never compiled. ecj (the compiler this build
//  uses) emits a CLASS FILE whose constructor throws java.lang.Error, so
//  surefire discovers all four methods, runs them, and counts them. The test
//  COUNT is therefore not a compile signal — only `Failures: 0, Errors: 0`
//  is. My check 2 told you to grep for the count and so could be satisfied by
//  four tests that never executed a line of their own body. Same family as
//  Day-11's `test-compile BUILD SUCCESS does not mean it compiles`; I had the
//  lesson and still wrote the count as the gate.
//
//  Re-run check 2 after the fix: 128 AND `Failures: 0, Errors: 0`.
//
//  ════════════════════════════════════════════════════════════════════════
//  9(xi) THE BUILD COMPILES NOW — and my counter model was wrong
//  ════════════════════════════════════════════════════════════════════════
//
//  9(x) worked: `Unresolved compilation problems` = 0, `Errors: 0`. The three
//  remaining results are real test FAILURES — the bodies ran and disagreed
//  with the numbers I predicted. All three predictions were mine, and two of
//  them were wrong about Redis rather than about PayNest.
//
//  I MEASURED the real semantics with four throwaway probes (now deleted)
//  instead of reasoning further. What they showed:
//
//  ── FACT 1: the statistics counters are ASYNCHRONOUS ────────────────────
//
//      c().clear(); c().clearStatistics();
//      c().put("k1", v());
//      dump("right after put");   → puts=0      ← the put HAS happened
//      Thread.sleep(1000);
//      dump("after 1s sleep");    → puts=1
//      Thread.sleep(3000);
//      dump("after 4s total");    → puts=1      ← stable, not drifting
//
//  Lettuce completes the write on a connection callback, and the collector
//  increments THERE, so a counter read immediately after the operation that
//  caused it can still be 0. Repeated reads with nothing in between return
//  the same stale number; it is a race with the Redis round trip, not a
//  lag-per-read.
//
//  This is why `assertEquals(2L, stats().getPuts())` read 1 at line 329: two
//  puts had happened, one had been counted.
//
//  ── FACT 2: clear() REGISTERS A DELETE, and it arrives late ─────────────
//
//  My 9(iii) said "get the order wrong and clear() itself may register a
//  delete" — then I built every expected value as if it could not. It does,
//  when the cache is non-empty:
//
//      after reset                deletes=0
//      after 1st getBalance       deletes=1    ← the @BeforeEach clear()
//
//  So `assertEquals(1L, stats().getDeletes())` read 2 at line 288: one from
//  the evictor, one from my own @BeforeEach arriving inside the test window.
//  My instruction to call clear() before clearStatistics() does NOT protect
//  you, because the delete is not counted yet when clearStatistics() runs.
//
//  ── FACT 3: the retry read count is 5, not 4 — and 5 is correct ─────────
//
//  Not a Redis issue; my arithmetic. Each attempt reads the receiver TWICE —
//  findByIdForUpdate at TransferService:100/106, then findById at :143 (the
//  deliberate re-read for the credit). The conflict fires on the receiver's
//  second findById (`receiverReads % 2 == 0`), and findByIdForUpdate also
//  increments the counter, so the interleaving across two attempts totals 5.
//  I wrote 4 without tracing it. Your code and the harness are both right.
//
//  ── 9(xi) WHAT TO CHANGE ────────────────────────────────────────────────
//
//  9(xi)(i) — add an Awaitility-style wait helper and assert THROUGH it, so
//      every count tolerates the async gap without tolerating a wrong value:
//
//          private void awaitStat(String what, long expected,
//                                 java.util.function.ToLongFunction<CacheStatistics> read)
//
//      Poll read.applyAsLong(stats()) until it equals `expected` or ~2s
//      elapses, then assertEquals(expected, <last value read>, what).
//      ⚠️ It must FAIL on timeout with the last observed number, not pass —
//      a helper that gives up quietly turns every assertion into a no-op and
//      would make mutation 9(viii)(a) pass with the evictor deleted.
//
//      ⚠️ AWAITILITY IS NOT ON THIS CLASSPATH. I nearly told you to use
//      `await().atMost(...)`; `dependency:list | grep -i awaitility` returns
//      nothing, so spring-boot-starter-test here does not bring it. Write the
//      loop by hand (poll, sleep ~25ms, cap the total wait, assert after) or
//      add the dependency deliberately — do not add an import that will not
//      resolve. Checked before writing this line, because I have shipped an
//      API from memory before.
//
//  9(xi)(ii) — stop @BeforeEach's clear() from polluting `deletes`. Simplest
//      correct order, given FACT 2:
//
//          walletCache().clear();
//          <wait until stats().getDeletes() stops changing, OR just>
//          walletCache().clearStatistics();   ← AFTER the delete is counted
//
//      Cleanest alternative, and my recommendation: clear the keys with
//      `jdbc`-free Redis truncation BEFORE statistics matter — i.e. call
//      clear(), then await the delete count settling, THEN clearStatistics().
//      Either way the invariant to establish is: at the first line of every
//      @Test, getDeletes() == 0 and it will stay 0 until the test causes a
//      delete. Assert that invariant in @BeforeEach rather than trusting it.
//
//  9(xi)(iii) — line 388: change the expected receiver-read count from 4 to
//      **5**, and add a one-line comment saying why (two reads per attempt,
//      findByIdForUpdate + the deliberate findById re-read, across two
//      attempts). Keep the assertion — it is still what proves the retry
//      actually happened.
//
//  9(xi)(iv) — the `puts` assertions in 9(iv) and 9(vi) go through the same
//      awaitStat helper. Do not simply delete them: `puts` is what
//      distinguishes "the value was stored" from "the miss was counted", and
//      9(iv)'s four-way assertion was the point of that test.
//
//  🔴 WHAT THIS DOES NOT CHANGE. The assertions stay EXACT (== 1, == 2, == 5).
//  The async gap justifies WAITING for a number, never widening it to >=.
//  If you find yourself relaxing an assertion to make it pass, that is the
//  moment the test stops being able to catch the money bug it exists for.
//
//  🔴 AND NOTE WHICH ASSERTIONS FAILED: 329 (a warm-up `puts`), 288 (deletes
//  polluted by my own fixture), 388 (my arithmetic). NOT ONE of them was the
//  eviction assertion I built the step around — `deletes == 2` after a
//  transfer never got to run at 336, because 329 failed first. So the step's
//  central claim is still UNTESTED, and 9(iv) passing tells us the cache
//  works; it does not yet tell us the evictor does. That is what the re-run
//  must establish.
//
//  Then delete every comment in this file — 9(i) through 9(xi).
//
//
//  ── 9(ix) WHAT THIS FILE DOES NOT TEST ──────────────────────────────────
//
//  State it rather than leaving it implied: nothing here tests the TTL (a
//  10m expiry cannot be observed in a test run), nor the CacheErrorHandler
//  at CacheConfig:77-84 that makes a Redis outage degrade instead of fail.
//  That second one is the governing rule's load-bearing component and it is
//  still untested — killing Redis mid-suite is the only honest way, and it
//  is not this step.
//
//  ════════════════════════════════════════════════════════════════════════
//  Delete every comment above once the code below is written and green.
//  ════════════════════════════════════════════════════════════════════════
