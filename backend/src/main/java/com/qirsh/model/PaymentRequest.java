package com.qirsh.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Someone asks someone else for money. The wallets are plain ids, so loading this never loads a wallet before it is locked. */
@Entity
@Table(name = "payment_requests")
public class PaymentRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "requester_wallet_id", updatable = false)
    private long requesterWalletId;

    @Column(name = "payer_wallet_id", updatable = false)
    private long payerWalletId;

    @Column(updatable = false)
    private long amount;

    /** What the requester wrote, or null. */
    @Column(updatable = false)
    private String note;

    @Enumerated(EnumType.STRING)
    private RequestStatus status = RequestStatus.PENDING;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "ended_at")
    private Instant endedAt;

    /** The last payment for it that had to wait for a check, or null. */
    @Column(name = "held_transfer_id")
    private Long heldTransferId;

    /** Null unless it was paid. */
    @Column(name = "transfer_id")
    private Long transferId;

    protected PaymentRequest() {
    }

    public PaymentRequest(long requesterWalletId, long payerWalletId, long amount, String note) {
        this.requesterWalletId = requesterWalletId;
        this.payerWalletId = payerWalletId;
        this.amount = amount;
        this.note = note;
    }

    public void paidWith(Transfer transfer) {
        transferId = transfer.getId();
        end(RequestStatus.PAID);
    }

    public void waitsFor(HeldTransfer held) {
        heldTransferId = held.getId();
    }

    public void end(RequestStatus status) {
        this.status = status;
        endedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public long getRequesterWalletId() {
        return requesterWalletId;
    }

    public long getPayerWalletId() {
        return payerWalletId;
    }

    public long getAmount() {
        return amount;
    }

    public String getNote() {
        return note;
    }

    public RequestStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getHeldTransferId() {
        return heldTransferId;
    }

    public Long getTransferId() {
        return transferId;
    }
}
