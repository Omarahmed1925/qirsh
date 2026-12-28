package com.qirsh.model;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A payment that waits for an admin, or did. No money has moved unless it was released. The wallets are plain ids, so
 * loading this never loads a wallet before it is locked.
 */
@Entity
@Table(name = "held_transfers")
public class HeldTransfer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "from_wallet_id", updatable = false)
    private long fromWalletId;

    @Column(name = "to_wallet_id", updatable = false)
    private long toWalletId;

    @Column(updatable = false)
    private long amount;

    /** What the sender wrote, or null. */
    @Column(updatable = false)
    private String note;

    @Column(name = "idempotency_key", updatable = false)
    private UUID idempotencyKey;

    @Column(name = "new_recipient", updatable = false)
    private boolean newRecipient;

    @Column(name = "daily_total", updatable = false)
    private boolean dailyTotal;

    @Enumerated(EnumType.STRING)
    private HeldStatus status = HeldStatus.HELD;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "decided_by_user_id")
    private Long decidedByUserId;

    @Column(name = "decided_at")
    private Instant decidedAt;

    /** The transfer that moved the money. Null unless it was released. */
    @Column(name = "transfer_id")
    private Long transferId;

    protected HeldTransfer() {
    }

    public HeldTransfer(long fromWalletId, long toWalletId, long amount, UUID idempotencyKey, String note,
            Set<HoldReason> reasons) {
        this.fromWalletId = fromWalletId;
        this.toWalletId = toWalletId;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
        this.note = note;
        this.newRecipient = reasons.contains(HoldReason.NEW_RECIPIENT);
        this.dailyTotal = reasons.contains(HoldReason.DAILY_TOTAL);
    }

    public boolean matches(long fromWalletId, long toWalletId, long amount) {
        return this.fromWalletId == fromWalletId && this.toWalletId == toWalletId && this.amount == amount;
    }

    public void release(Transfer transfer, long adminId) {
        decide(HeldStatus.RELEASED, adminId);
        transferId = transfer.getId();
    }

    public void decline(long adminId) {
        decide(HeldStatus.DECLINED, adminId);
    }

    /** By the sender, so no admin is stored. */
    public void cancel() {
        decide(HeldStatus.CANCELLED, null);
    }

    private void decide(HeldStatus decision, Long adminId) {
        status = decision;
        decidedByUserId = adminId;
        decidedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public long getFromWalletId() {
        return fromWalletId;
    }

    public long getToWalletId() {
        return toWalletId;
    }

    public String getNote() {
        return note;
    }

    public long getAmount() {
        return amount;
    }

    public HeldStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getTransferId() {
        return transferId;
    }
}
