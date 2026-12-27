package com.qirsh.model;

import java.time.Duration;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** The wrong passwords sent for one email. After too many, every login for that email has to wait. */
@Entity
@Table(name = "login_attempts")
public class LoginAttempts {

    private static final int TRIES = 5;
    /** Also how long a wrong password is remembered. */
    private static final Duration WAIT = Duration.ofMinutes(15);

    @Id
    @Column(name = "email_hash")
    private String emailHash;

    @Column(name = "wrong_passwords")
    private int wrongPasswords;

    @Column(name = "last_wrong_at")
    private Instant lastWrongAt;

    protected LoginAttempts() {
    }

    public LoginAttempts(String emailHash) {
        this.emailHash = emailHash;
    }

    public void addWrongPassword(Instant now) {
        wrongPasswords = isForgotten(now) ? 1 : wrongPasswords + 1;
        lastWrongAt = now;
    }

    public boolean mustWait(Instant now) {
        return wrongPasswords >= TRIES && !isForgotten(now);
    }

    /** Rounded up, so a wait that isn't over never says 0. */
    public long secondsLeft(Instant now) {
        long millis = Duration.between(now, lastWrongAt.plus(WAIT)).toMillis();
        return Math.clamp(Math.ceilDiv(millis, 1000), 1, WAIT.toSeconds());
    }

    private boolean isForgotten(Instant now) {
        return lastWrongAt == null || !lastWrongAt.plus(WAIT).isAfter(now);
    }
}
