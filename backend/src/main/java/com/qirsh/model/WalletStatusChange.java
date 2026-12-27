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

/** An admin froze or unfroze a wallet. Never updated or deleted: a database trigger refuses both. */
@Entity
@Immutable
@Table(name = "wallet_status_changes")
public class WalletStatusChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "wallet_id")
    private Wallet wallet;

    /** What the wallet became. */
    @Enumerated(EnumType.STRING)
    private WalletStatus status;

    /** For admins only. It never goes to the wallet's owner, a log or an event. */
    private String reason;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "admin_user_id")
    private User admin;

    @Column(name = "created_at")
    private Instant createdAt = Instant.now();

    protected WalletStatusChange() {
    }

    public WalletStatusChange(Wallet wallet, String reason, User admin) {
        this.wallet = wallet;
        this.status = wallet.getStatus();
        this.reason = reason;
        this.admin = admin;
    }
}
