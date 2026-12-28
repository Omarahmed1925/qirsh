package com.qirsh.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.RecoveryCode;

public interface RecoveryCodeRepository extends JpaRepository<RecoveryCode, String> {

    int countByUserId(long userId);

    /** Returns 1 if the code was there. */
    @Modifying
    @Query("delete from RecoveryCode c where c.hash = :hash and c.userId = :userId")
    int use(String hash, long userId);

    @Modifying
    @Query("delete from RecoveryCode c where c.userId = :userId")
    void deleteAllOf(long userId);
}
