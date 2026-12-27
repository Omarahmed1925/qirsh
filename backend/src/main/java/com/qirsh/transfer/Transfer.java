package com.qirsh.transfer;

import java.time.Instant;
import java.util.UUID;

import com.qirsh.user.User;
import com.qirsh.wallet.Wallet;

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

    /** The transfer that this one moved back. Null for a normal transfer. */
    @Column(name = "reverses_transfer_id")
    private Long reversesTransferId;

    /** The admin who made this reversal. Null for a normal transfer. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reversed_by_user_id")
    private User reversedBy;

    protected Transfer() {
    }

    Transfer(Wallet from, Wallet to, long amount, UUID idempotencyKey) {
        this.from = from;
        this.to = to;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
    }

    boolean matches(Wallet from, Wallet to, long amount) {
        return this.from.getId().equals(from.getId())
                && this.to.getId().equals(to.getId())
                && this.amount == amount;
    }

    void markAsReversalOf(Transfer first, User admin) {
        this.reversesTransferId = first.id;
        this.reversedBy = admin;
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
