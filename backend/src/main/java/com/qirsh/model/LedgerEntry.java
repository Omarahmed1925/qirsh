package com.qirsh.model;

import java.time.Instant;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/** One side of a transfer. Never updated or deleted: a database trigger refuses both. */
@Entity
@Immutable
@Table(name = "ledger_entries")
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transfer_id")
    private Transfer transfer;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "wallet_id")
    private Wallet wallet;

    @Enumerated(EnumType.STRING)
    private Direction direction;

    private long amount;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    protected LedgerEntry() {
    }

    private LedgerEntry(Transfer transfer, Wallet wallet, Direction direction) {
        this.transfer = transfer;
        this.wallet = wallet;
        this.direction = direction;
        this.amount = transfer.getAmount();
    }

    public static LedgerEntry debit(Transfer transfer) {
        return new LedgerEntry(transfer, transfer.getFrom(), Direction.DEBIT);
    }

    public static LedgerEntry credit(Transfer transfer) {
        return new LedgerEntry(transfer, transfer.getTo(), Direction.CREDIT);
    }
}
