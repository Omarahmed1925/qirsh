package com.qirsh.model;

import java.time.Instant;
import java.util.UUID;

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

@Entity
@Table(name = "transfers")
public class Transfer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "from_wallet_id", updatable = false)
    private Wallet from;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "to_wallet_id", updatable = false)
    private Wallet to;

    @Column(updatable = false)
    private long amount;

    @Enumerated(EnumType.STRING)
    private TransferStatus status = TransferStatus.COMPLETED;

    @Column(name = "idempotency_key", updatable = false)
    private UUID idempotencyKey;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt = Instant.now();

    /** What the sender wrote, or null. */
    @Column(updatable = false)
    private String note;

    /** The transfer that this one moved back. Null for a normal transfer. */
    @Column(name = "reverses_transfer_id")
    private Long reversesTransferId;

    /** The admin who made this reversal. Null for a normal transfer. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reversed_by_user_id")
    private User reversedBy;

    /** Why. Null for a normal transfer, and for a reversal from before reasons were asked for. */
    @Column(name = "reversal_reason")
    private String reversalReason;

    protected Transfer() {
    }

    public Transfer(Wallet from, Wallet to, long amount, UUID idempotencyKey, String note) {
        this.from = from;
        this.to = to;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
        this.note = note;
    }

    /** Without the note: the same payment sent again with another note is still a repeat. */
    public boolean matches(Wallet from, Wallet to, long amount) {
        return this.from.getId().equals(from.getId())
                && this.to.getId().equals(to.getId())
                && this.amount == amount;
    }

    public void markAsReversalOf(Transfer first, User admin, String reason) {
        this.reversesTransferId = first.id;
        this.reversedBy = admin;
        this.reversalReason = reason;
    }

    public Long getId() {
        return id;
    }

    public Wallet getFrom() {
        return from;
    }

    public Wallet getTo() {
        return to;
    }

    public long getAmount() {
        return amount;
    }

    public String getNote() {
        return note;
    }

    public TransferStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getReversesTransferId() {
        return reversesTransferId;
    }
}
