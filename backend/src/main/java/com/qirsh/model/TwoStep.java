package com.qirsh.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** What makes someone's login codes. It counts only once it is confirmed. */
@Entity
@Table(name = "two_step")
public class TwoStep {

    @Id
    @Column(name = "user_id")
    private Long userId;

    /** Encrypted. */
    private byte[] secret;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "last_step")
    private long lastStep;

    protected TwoStep() {
    }

    public TwoStep(long userId, byte[] secret) {
        this.userId = userId;
        this.secret = secret;
    }

    public byte[] getSecret() {
        return secret;
    }

    public void replaceSecret(byte[] secret) {
        this.secret = secret;
        this.lastStep = 0;
    }

    public boolean isOn() {
        return confirmedAt != null;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public void confirm() {
        confirmedAt = Instant.now();
    }

    public long getLastStep() {
        return lastStep;
    }

    public void used(long step) {
        lastStep = step;
    }
}
