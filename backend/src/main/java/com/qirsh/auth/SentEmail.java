package com.qirsh.auth;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** An email we sent to an address: with a link, or without one if the address already had an account. */
@Entity
@Table(name = "sent_emails")
class SentEmail {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String email;

    /** Null if the email had no link. */
    @Column(name = "token_hash")
    private String tokenHash;

    @Column(name = "sent_at")
    private Instant sentAt;

    protected SentEmail() {
    }

    SentEmail(String email, String tokenHash, Instant sentAt) {
        this.email = email;
        this.tokenHash = tokenHash;
        this.sentAt = sentAt;
    }

    String getEmail() {
        return email;
    }

    boolean hasLink() {
        return tokenHash != null;
    }

    Instant getSentAt() {
        return sentAt;
    }
}
