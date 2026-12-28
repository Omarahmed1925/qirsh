package com.qirsh.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.LoginAttempts;

public interface LoginAttemptsRepository extends JpaRepository<LoginAttempts, String> {

    /** Makes everyone else who locks this row wait until our transaction ends. Works without a row, too. */
    @Query(value = "select cast(pg_advisory_xact_lock(hashtextextended(:hash, 0)) as text)", nativeQuery = true)
    String lock(String hash);
}
