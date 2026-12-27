package com.qirsh.books;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.qirsh.IntegrationTest;
import com.qirsh.transfer.TransferService;
import com.qirsh.wallet.WalletRepository;

/** Wallets with real money in them, and a way to break a balance for the length of one test. */
@IntegrationTest
abstract class BooksTestSupport {

    @Autowired TransferService transfers;
    @Autowired WalletRepository wallets;
    @Autowired JdbcTemplate db;
    @Autowired BooksCheck check;

    /** Every test class shares this database, so a balance left broken here would fail the others. */
    @AfterEach
    void theBooksAreAsTheyWere() {
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    void send(long from, long to, long amount) {
        transfers.transfer(from, to, amount, UUID.randomUUID());
    }

    static String newEmail() {
        return UUID.randomUUID() + "@test.example";
    }

    long walletWith(long amount) {
        return walletOf(newEmail(), amount);
    }

    long walletOf(String email, long amount) {
        long user = db.queryForObject("insert into users (email, password_hash) values (?, 'x') returning id",
                Long.class, email);
        long wallet = db.queryForObject("insert into wallets (user_id) values (?) returning id", Long.class, user);
        if (amount > 0) {
            send(systemWallet(), wallet, amount);
        }
        return wallet;
    }

    long systemWallet() {
        return wallets.findSystemWalletId().orElseThrow();
    }

    long balance(long wallet) {
        return db.queryForObject("select balance from wallets where id = ?", Long.class, wallet);
    }

    /** Adds to the stored balance behind the ledger's back, runs the test, and takes it off again. */
    void whileOffBy(long amount, long wallet, Runnable test) {
        add(amount, wallet);
        try {
            test.run();
        } finally {
            add(-amount, wallet);
        }
    }

    private void add(long amount, long wallet) {
        db.update("update wallets set balance = balance + ? where id = ?", amount, wallet);
    }

    /** Changes when any row is added, removed or updated: xmin is the transaction that last wrote the row. */
    String everyRow() {
        return db.queryForObject("""
                select concat_ws(' ',
                    (select md5(string_agg(w.xmin || w::text, ',' order by id)) from wallets w),
                    (select md5(string_agg(t.xmin || t::text, ',' order by id)) from transfers t),
                    (select md5(string_agg(e.xmin || e::text, ',' order by id)) from ledger_entries e))
                """, String.class);
    }
}
