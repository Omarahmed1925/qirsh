package com.qirsh.model;

import java.time.Duration;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The wrong passwords sent for one email, either from one place or from everywhere. After too many, the next login has to
 * wait. The number for one place is low, because it is one person who guesses. The number for everywhere is higher, so a
 * stranger who guesses doesn't lock the owner out.
 */
@Entity
@Table(name = "login_attempts")
public class LoginAttempts {

    public static final int FROM_ONE_PLACE = 5;
    public static final int FROM_EVERYWHERE = 50;
    /** Also how long a wrong password is remembered. */
    private static final Duration WAIT = Duration.ofMinutes(15);

    /** A hash of the email, or of the email and the place. */
    @Id
    @Column(name = "email_hash")
    private String hash;

    @Column(name = "wrong_passwords")
    private int wrongPasswords;

    @Column(name = "last_wrong_at")
    private Instant lastWrongAt;

    protected LoginAttempts() {
    }

    public LoginAttempts(String hash) {
        this.hash = hash;
    }

    public void addWrongPassword(Instant now) {
        wrongPasswords = isForgotten(now) ? 1 : wrongPasswords + 1;
        lastWrongAt = now;
    }

    public int getWrongPasswords() {
        return wrongPasswords;
    }

    public boolean mustWait(int tries, Instant now) {
        return wrongPasswords >= tries && !isForgotten(now);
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
