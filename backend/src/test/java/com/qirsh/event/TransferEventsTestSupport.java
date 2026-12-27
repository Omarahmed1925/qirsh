package com.qirsh.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import com.qirsh.transfer.Transfer;
import com.qirsh.transfer.TransferService;
import com.qirsh.wallet.WalletRepository;

/** Moving money, and looking at the events it leaves in the database. */
abstract class TransferEventsTestSupport {

    @Autowired TransferService service;
    @Autowired WalletRepository wallets;
    @Autowired JdbcTemplate db;

    @AfterEach
    void booksBalance() {
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    Transfer send(long from, long to, long amount) {
        return service.transfer(from, to, amount, UUID.randomUUID());
    }

    /** A new wallet with no money, so no transfer and no event. */
    long emptyWallet() {
        long user = db.queryForObject("insert into users (email, password_hash) values (?, 'x') returning id",
                Long.class, UUID.randomUUID() + "@test.example");
        return db.queryForObject("insert into wallets (user_id) values (?) returning id", Long.class, user);
    }

    Transfer topUp(long wallet, long amount) {
        return send(systemWallet(), wallet, amount);
    }

    long walletWith(long amount) {
        long wallet = emptyWallet();
        topUp(wallet, amount);
        return wallet;
    }

    long systemWallet() {
        return wallets.findSystemWalletId().orElseThrow();
    }

    long balance(long wallet) {
        return db.queryForObject("select balance from wallets where id = ?", Long.class, wallet);
    }

    long count(String table) {
        return db.queryForObject("select count(*) from " + table, Long.class);
    }

    String payload(long transferId) {
        return db.queryForObject("select payload from outbox_events where transfer_id = ?", String.class, transferId);
    }

    boolean isPublished(long transferId) {
        return db.queryForObject("select published_at is not null from outbox_events where transfer_id = ?",
                Boolean.class, transferId);
    }

    long waiting() {
        return db.queryForObject("select count(*) from outbox_events where published_at is null", Long.class);
    }

    /** The ids of the transfers whose events were written after this event, in the order they were written. */
    List<Long> transfersAfter(long outboxId) {
        return db.queryForList("select transfer_id from outbox_events where id > ? order by id", Long.class, outboxId);
    }

    long lastOutboxId() {
        return db.queryForObject("select coalesce(max(id), 0) from outbox_events", Long.class);
    }
}
