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

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String email;

    @Column(name = "password_hash")
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    private Role role = Role.USER;

    @Enumerated(EnumType.STRING)
    private UserStatus status = UserStatus.ACTIVE;

    /** Of the emails we send them. */
    @Enumerated(EnumType.STRING)
    private Language language = Language.EN;

    /** Null until the owner of this address has used an emailed link. Until then, nobody can use the account. */
    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    protected User() {
    }

    public User(String email) {
        this.email = email;
    }

    /** The person who can open this inbox chose a password. It replaces any password set before. */
    public void verify(String passwordHash, Instant now) {
        this.passwordHash = passwordHash;
        this.emailVerifiedAt = now;
    }

    public void setLanguage(Language language) {
        this.language = language;
    }

    public Long getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public Instant getEmailVerifiedAt() {
        return emailVerifiedAt;
    }

    public Language getLanguage() {
        return language;
    }

    public Role getRole() {
        return role;
    }

    public boolean isActive() {
        return status == UserStatus.ACTIVE;
    }
}
