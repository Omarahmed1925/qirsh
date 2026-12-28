package com.qirsh.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.TwoStep;

import jakarta.persistence.LockModeType;

public interface TwoStepRepository extends JpaRepository<TwoStep, Long> {

    @Query("select count(t) > 0 from TwoStep t where t.userId = :userId and t.confirmedAt is not null")
    boolean isOn(long userId);

    /** Locked, so of two logins with the same code only one gets in. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TwoStep t where t.userId = :userId")
    Optional<TwoStep> findForUpdate(long userId);
}
