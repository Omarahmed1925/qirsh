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

/** Something that happened to someone's wallet. The wallets are plain ids, so this never loads one before it is locked. */
@Entity
@Table(name = "notifications")
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "wallet_id", updatable = false)
    private long walletId;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false)
    private NotificationKind kind;

    /** The other person's, or null. */
    @Column(name = "other_wallet_id", updatable = false)
    private Long otherWalletId;

    @Column(updatable = false)
    private Long amount;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "read_at")
    private Instant readAt;

    protected Notification() {
    }

    public Notification(long walletId, NotificationKind kind, Long otherWalletId, Long amount) {
        this.walletId = walletId;
        this.kind = kind;
        this.otherWalletId = otherWalletId;
        this.amount = amount;
    }
}
