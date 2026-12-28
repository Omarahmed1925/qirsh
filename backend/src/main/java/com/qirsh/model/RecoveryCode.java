package com.qirsh.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Works once in place of a code from the app. */
@Entity
@Table(name = "recovery_codes")
public class RecoveryCode {

    /** Made from the code and its owner, with our key. */
    @Id
    @Column(name = "code_hash")
    private String hash;

    @Column(name = "user_id", updatable = false)
    private long userId;

    protected RecoveryCode() {
    }

    public RecoveryCode(String hash, long userId) {
        this.hash = hash;
        this.userId = userId;
    }
}
