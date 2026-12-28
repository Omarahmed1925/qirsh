package com.qirsh.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.domain.Persistable;

/** What a savings jar is called and whose it is. Its money is in a wallet with the same id. */
@Entity
@Table(name = "jars")
public class Jar implements Persistable<Long> {

    @Id
    @Column(name = "wallet_id")
    private Long walletId;

    @Column(name = "owner_wallet_id", updatable = false)
    private long ownerWalletId;

    private String name;

    /** Piasters, or null. */
    private Long goal;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "closed_at")
    private Instant closedAt;

    protected Jar() {
    }

    public Jar(long walletId, long ownerWalletId, String name, Long goal) {
        this.walletId = walletId;
        this.ownerWalletId = ownerWalletId;
        this.name = name;
        this.goal = goal;
    }

    public void setGoal(Long goal) {
        this.goal = goal;
    }

    /** Only for a jar whose wallet is locked and empty. */
    public void close() {
        closedAt = Instant.now();
    }

    @Override
    public Long getId() {
        return walletId;
    }

    /** A jar is only saved by name when it's made. Its id is known by then, so Spring Data couldn't tell. */
    @Override
    public boolean isNew() {
        return true;
    }

    public String getName() {
        return name;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
