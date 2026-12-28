package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.qirsh.IntegrationTest;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Transfer;
import com.qirsh.repository.WalletRepository;

@IntegrationTest
class TransferServiceTest {

    @Autowired TransferService service;
    @Autowired WalletRepository wallets;
    @Autowired JdbcTemplate db;

    /** Holds after every test, whatever it did: money is never made or lost, and history explains every balance. */
    @AfterEach
    void booksBalance() {
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
        assertThat(db.queryForList("""
                select w.id from wallets w left join ledger_entries e on e.wallet_id = w.id
                group by w.id
                having w.balance <> coalesce(sum(case e.direction when 'CREDIT' then e.amount else -e.amount end), 0)
                """)).as("wallets whose balance doesn't match their ledger").isEmpty();
        assertThat(db.queryForList("""
                select t.id from transfers t left join ledger_entries e on e.transfer_id = t.id
                group by t.id having count(e.id) <> 2
                """)).as("transfers without exactly one debit and one credit").isEmpty();
    }

    @Test
    void movesMoneyAndWritesOneDebitAndOneCredit() {
        long alice = walletWith(10_000);
        long bob = walletWith(0);

        Transfer transfer = send(alice, bob, 2_550);

        assertThat(balance(alice)).isEqualTo(7_450);
        assertThat(balance(bob)).isEqualTo(2_550);
        assertThat(db.queryForList(
                "select wallet_id || ' ' || direction || ' ' || amount from ledger_entries where transfer_id = ? order by id",
                String.class, transfer.getId()))
                .containsExactly(alice + " DEBIT 2550", bob + " CREDIT 2550");
    }

    @Test
    void refusesToOverdrawAndLeavesNoTrace() {
        long alice = walletWith(1_000);
        long bob = walletWith(0);
        long before = count("transfers");

        assertRefused(() -> send(alice, bob, 1_001), "INSUFFICIENT_BALANCE");

        assertThat(balance(alice)).isEqualTo(1_000);
        assertThat(balance(bob)).isZero();
        assertThat(count("transfers")).isEqualTo(before);
    }

    @Test
    void canSpendTheVeryLastPiaster() {
        long alice = walletWith(1_000);
        send(alice, walletWith(0), 1_000);
        assertThat(balance(alice)).isZero();
    }

    /** Money for exactly 50 of these exists, so exactly 50 must succeed. */
    @Test
    @Timeout(60)
    void hundredSimultaneousTransfersNeverGoBelowZero() throws Exception {
        long alice = walletWith(5_000);
        long bob = walletWith(0);

        List<Object> results = allAtOnce(100, i -> send(alice, bob, 100));

        assertThat(results).filteredOn(Transfer.class::isInstance).hasSize(50);
        assertThat(results).filteredOn(r -> r instanceof ApiException e && e.getCode().equals("INSUFFICIENT_BALANCE"))
                .hasSize(50);
        assertThat(balance(alice)).isZero();
        assertThat(balance(bob)).isEqualTo(5_000);
        // The balance after each step, not only at the end.
        assertThat(db.queryForObject("""
                select min(running) from (
                    select sum(case direction when 'CREDIT' then amount else -amount end) over (order by id) as running
                    from ledger_entries where wallet_id = ?) steps
                """, Long.class, alice)).isZero();
    }

    /** Without lock ordering, PostgreSQL kills some of these with "deadlock detected". */
    @Test
    @Timeout(60)
    void transfersInBothDirectionsDontDeadlock() throws Exception {
        long alice = walletWith(10_000);
        long bob = walletWith(10_000);

        List<Object> results = allAtOnce(100, i -> i % 2 == 0 ? send(alice, bob, 100) : send(bob, alice, 100));

        assertThat(results).allMatch(Transfer.class::isInstance);
        assertThat(balance(alice)).isEqualTo(10_000);
        assertThat(balance(bob)).isEqualTo(10_000);
    }

    @Test
    @Timeout(60)
    void theSameRequestSentManyTimesMovesMoneyOnce() throws Exception {
        long alice = walletWith(1_000);
        long bob = walletWith(0);
        UUID key = UUID.randomUUID();

        List<Object> results = allAtOnce(20, i -> service.transfer(alice, bob, 400, key));

        assertThat(results).allMatch(Transfer.class::isInstance);
        assertThat(results.stream().map(r -> ((Transfer) r).getId()).distinct()).hasSize(1);
        assertThat(balance(alice)).isEqualTo(600);
    }

    @Test
    void aKeyCantBeReusedForADifferentRequest() {
        long alice = walletWith(1_000);
        long bob = walletWith(0);
        UUID key = UUID.randomUUID();
        service.transfer(alice, bob, 400, key);

        assertRefused(() -> service.transfer(alice, bob, 401, key), "IDEMPOTENCY_KEY_REUSED");
        assertThat(balance(alice)).isEqualTo(600);
    }

    @Test
    void frozenWalletsCantSendOrReceive() {
        long alice = walletWith(1_000);
        long bob = walletWith(1_000);
        db.update("update wallets set status = 'FROZEN' where id = ?", alice);

        assertRefused(() -> send(alice, bob, 100), "WALLET_FROZEN");
        assertRefused(() -> send(bob, alice, 100), "RECIPIENT_UNAVAILABLE");
    }

    @Test
    void aTransferCanIgnoreAFreezeButNoOtherRule() {
        long alice = walletWith(1_000);
        long bob = walletWith(1_000);
        db.update("update wallets set status = 'FROZEN' where id = ?", alice);

        service.transfer(alice, bob, 400, UUID.randomUUID(), null, true);
        service.transfer(bob, alice, 100, UUID.randomUUID(), null, true);
        assertThat(balance(alice)).isEqualTo(700);
        assertThat(balance(bob)).isEqualTo(1_300);

        assertRefused(() -> service.transfer(alice, bob, 701, UUID.randomUUID(), null, true), "INSUFFICIENT_BALANCE");
        assertRefused(() -> service.transfer(alice, alice, 1, UUID.randomUUID(), null, true), "SAME_WALLET");
        assertRefused(() -> service.transfer(alice, bob, 0, UUID.randomUUID(), null, true), "INVALID_AMOUNT");
        assertThat(balance(alice)).isEqualTo(700);
    }

    @Test
    void refusesSendingToYourself() {
        long alice = walletWith(1_000);
        assertRefused(() -> send(alice, alice, 100), "SAME_WALLET");
    }

    @ParameterizedTest
    @ValueSource(longs = { 0, -1, Long.MIN_VALUE })
    void refusesAmountsThatArentPositive(long amount) {
        long alice = walletWith(1_000);
        long bob = walletWith(1_000);
        assertRefused(() -> send(alice, bob, amount), "INVALID_AMOUNT");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "update ledger_entries set amount = 1",
            "delete from ledger_entries",
            "truncate ledger_entries" })
    void theDatabaseItselfRefusesToChangeHistory(String sql) {
        send(walletWith(100), walletWith(0), 100);
        assertThatThrownBy(() -> db.execute(sql)).hasMessageContaining("append-only");
    }

    @Test
    void theDatabaseItselfRefusesANegativeUserBalance() {
        long alice = walletWith(100);
        assertThatThrownBy(() -> db.update("update wallets set balance = -1 where id = ?", alice))
                .hasMessageContaining("wallets_user_balance_not_negative");
    }

    // ---------- helpers ----------

    private Transfer send(long from, long to, long amount) {
        return service.transfer(from, to, amount, UUID.randomUUID());
    }

    /** A new user and wallet, funded by a real top-up so the books still balance. */
    private long walletWith(long amount) {
        long user = db.queryForObject("insert into users (email, password_hash) values (?, 'x') returning id",
                Long.class, UUID.randomUUID() + "@test.example");
        long wallet = db.queryForObject("insert into wallets (user_id) values (?) returning id", Long.class, user);
        if (amount > 0) {
            send(wallets.findSystemWalletId().orElseThrow(), wallet, amount);
        }
        return wallet;
    }

    private long balance(long wallet) {
        return db.queryForObject("select balance from wallets where id = ?", Long.class, wallet);
    }

    private long count(String table) {
        return db.queryForObject("select count(*) from " + table, Long.class);
    }

    private static void assertRefused(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getCode()).isEqualTo(code));
    }

    private interface Task {
        Object run(int index);
    }

    /** Runs the task on n threads released together. Returns each result, or the exception it threw. */
    private static List<Object> allAtOnce(int n, Task task) throws Exception {
        try (var pool = Executors.newFixedThreadPool(n)) {
            var ready = new CountDownLatch(n);
            var go = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            IntStream.range(0, n).forEach(i -> futures.add(pool.submit((Callable<Object>) () -> {
                ready.countDown();
                go.await();
                try {
                    return task.run(i);
                } catch (Exception e) {
                    return e;
                }
            })));
            ready.await(10, TimeUnit.SECONDS);
            go.countDown();
            List<Object> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
