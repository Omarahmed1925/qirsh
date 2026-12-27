package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.qirsh.service.BooksCheck.Difference;
import com.qirsh.service.BooksCheck.Result;

class BooksCheckTest extends BooksTestSupport {

    @Autowired TransactionTemplate transaction;

    @Test
    void aWalletWithoutAnyEntriesMatchesAtZero() {
        walletWith(0);
        assertMatches(check.run());
    }

    @Test
    void reportsOnlyTheWalletWhoseBalanceWasChanged() {
        long alice = walletWith(1_000);
        send(alice, walletWith(500), 300);

        whileOffBy(25, alice, () -> {
            Result result = check.run();
            assertThat(result.matches()).isFalse();
            assertThat(result.differing()).isEqualTo(1);
            assertThat(result.listed()).containsExactly(difference(alice, 725, 700, 25));
            assertThat(result.sum()).isEqualTo(25);
        });
    }

    @Test
    void reportsAWalletWithMoneyButNoEntries() {
        long empty = walletWith(0);
        whileOffBy(40, empty, () -> assertThat(check.run().listed()).containsExactly(difference(empty, 40, 0, 40)));
    }

    @Test
    void reportsBothWalletsWhenTheirDifferencesCancelOut() {
        long alice = walletWith(1_000);
        long bob = walletWith(1_000);

        whileOffBy(-10, alice, () -> whileOffBy(10, bob, () -> {
            Result result = check.run();
            assertThat(result.matches()).isFalse();
            assertThat(result.differing()).isEqualTo(2);
            assertThat(result.listed())
                    .containsExactly(difference(alice, 990, 1_000, -10), difference(bob, 1_010, 1_000, 10));
            assertThat(result.sum()).isZero();
        }));
    }

    @Test
    void reportsTheSystemWalletLikeAnyOther() {
        walletWith(1_000);
        long system = systemWallet();
        long before = balance(system);

        whileOffBy(-7, system, () -> assertThat(check.run().listed())
                .containsExactly(difference(system, before - 7, before, -7)));
    }

    /** The ledger explains every balance here, but money was made: only the sum shows it. */
    @Test
    void aSumThatIsntZeroIsADifferenceEvenIfEveryWalletMatches() {
        long alice = walletWith(1_000);
        long bob = walletWith(0);
        long transfer = db.queryForObject("""
                insert into transfers (from_wallet_id, to_wallet_id, amount, idempotency_key)
                values (?, ?, 60, ?) returning id
                """, Long.class, alice, bob, UUID.randomUUID());
        enter(transfer, alice, "DEBIT", -60);
        try {
            Result result = check.run();
            assertThat(result.matches()).isFalse();
            assertThat(result.differing()).isZero();
            assertThat(result.sum()).isEqualTo(-60);
        } finally {
            // The ledger can't be changed, so the missing half is added instead.
            enter(transfer, bob, "CREDIT", 60);
        }
        assertMatches(check.run());
    }

    private void enter(long transfer, long wallet, String direction, long change) {
        db.update("insert into ledger_entries (transfer_id, wallet_id, direction, amount) values (?, ?, ?, 60)",
                transfer, wallet, direction);
        db.update("update wallets set balance = balance + ? where id = ?", change, wallet);
    }

    /** A balance typed in by hand can be so large that the sum, or the difference, doesn't fit in a long. */
    @Test
    void anAbsurdBalanceIsStillReported() {
        long alice = walletWith(0);
        long bob = walletWith(0);

        whileOffBy(Long.MAX_VALUE, alice, () -> whileOffBy(Long.MAX_VALUE, bob, () -> {
            Result result = check.run();
            assertThat(result.listed()).extracting(Difference::walletId).containsExactly(alice, bob);
            assertThat(result.sum()).isEqualTo(BigInteger.valueOf(Long.MAX_VALUE).shiftLeft(1));
        }));
    }

    /**
     * A check after every ten payments, while the rest go on. It has to start in the middle of them: before the
     * first commit, even a check that read wallets and ledger one after the other would find no difference.
     */
    @Test
    @Timeout(60)
    void neverSeesHalfOfATransfer() throws Exception {
        long[] people = { walletWith(10_000), walletWith(10_000), walletWith(10_000), walletWith(10_000) };
        long system = systemWallet();
        List<Future<?>> payments = new ArrayList<>();

        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int i = 0; i < 300; i++) {
                long from = i % 5 == 4 ? system : people[i % 4];
                long to = people[(i + 1) % 4];
                payments.add(pool.submit(() -> send(from, to, 10)));
            }
            for (int i = 0; i < payments.size(); i += 10) {
                payments.get(i).get();
                assertMatches(check.run());
            }
        }

        for (var payment : payments) {
            payment.get();
        }
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    @Test
    @Timeout(30)
    void doesntWaitForATransferThatHoldsItsLocks() {
        long alice = walletWith(1_000);
        long bob = walletWith(0);

        transaction.executeWithoutResult(open -> {
            send(alice, bob, 100);
            assertMatches(CompletableFuture.supplyAsync(check::run).orTimeout(5, TimeUnit.SECONDS).join());
        });

        assertThat(balance(bob)).isEqualTo(100);
    }

    @Test
    void changesNothing() {
        long alice = walletWith(1_000);
        String before = everyRow();
        check.run();
        assertThat(everyRow()).isEqualTo(before);

        whileOffBy(5, alice, () -> {
            String broken = everyRow();
            check.run();
            assertThat(everyRow()).isEqualTo(broken);
        });
    }

    static void assertMatches(Result result) {
        assertThat(result.matches()).as("%s", result).isTrue();
        assertThat(result.differing()).isZero();
        assertThat(result.listed()).isEmpty();
        assertThat(result.sum()).isZero();
        assertThat(result.wallets()).isPositive();
    }

    private static Difference difference(long wallet, long stored, long ledger, long difference) {
        return new Difference(wallet, stored, BigInteger.valueOf(ledger), BigInteger.valueOf(difference));
    }
}
