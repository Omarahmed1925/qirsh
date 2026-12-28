package com.qirsh.model;

import java.time.Instant;
import java.util.UUID;

import org.springframework.data.domain.Persistable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

/** One time that someone logged in. Its token stops working when this is ended. */
@Entity
@Table(name = "logins")
public class Login implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "user_id", updatable = false)
    private long userId;

    @Column(updatable = false)
    private String device;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", updatable = false)
    private Instant expiresAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Transient
    private boolean isNew;

    protected Login() {
    }

    public Login(long userId, String device, Instant createdAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.device = device;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.isNew = true;
    }

    @Override
    public UUID getId() {
        return id;
    }

    /** It chooses its own id, so without this, saving would first look for it in the database. */
    @Override
    public boolean isNew() {
        return isNew;
    }
}
