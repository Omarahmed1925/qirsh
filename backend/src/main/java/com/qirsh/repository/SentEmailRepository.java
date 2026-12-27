package com.qirsh.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.SentEmail;

public interface SentEmailRepository extends JpaRepository<SentEmail, Long> {

    /**
     * Makes everyone else who locks this address wait until our transaction ends. It works for an address that
     * has no row to lock yet.
     */
    @Query(value = "select cast(pg_advisory_xact_lock(hashtextextended(:email, 0)) as text)", nativeQuery = true)
    String lockAddress(String email);

    List<SentEmail> findByEmailAndSentAtAfter(String email, Instant time);

    Optional<SentEmail> findByTokenHash(String tokenHash);
}
