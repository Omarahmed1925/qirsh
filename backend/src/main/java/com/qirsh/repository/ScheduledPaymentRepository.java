package com.qirsh.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.ScheduledPaymentResponse;
import com.qirsh.model.ScheduledPayment;

import jakarta.persistence.LockModeType;

public interface ScheduledPaymentRepository extends JpaRepository<ScheduledPayment, Long> {

    /** SELECT ... FOR UPDATE: paying it and stopping it wait for each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from ScheduledPayment p where p.id = :id")
    Optional<ScheduledPayment> findByIdForUpdate(long id);

    @Query("select p from ScheduledPayment p where p.fromWalletId = :walletId and p.nextOn is not null")
    List<ScheduledPayment> findPlanned(long walletId);

    long countByFromWalletIdAndCreatedAtAfter(long walletId, Instant time);

    /** One that is being paid right now is locked, so this waits for it. Returns how many were stopped. */
    @Modifying
    @Query("""
            update ScheduledPayment p set p.nextOn = null
            where p.nextOn is not null and p.fromWalletId = (select w.id from Wallet w where w.user.id = :userId)
            """)
    int stopAllOf(long userId);

    /** The next to be paid first. */
    @Query("""
            select new com.qirsh.dto.ScheduledPaymentResponse(p.id, u.email, p.amount, p.note, p.repeats, p.nextOn, p.lastMissedOn)
            from ScheduledPayment p join Wallet w on w.id = p.toWalletId join w.user u
            where p.fromWalletId = :walletId and p.nextOn is not null order by p.nextOn, p.id
            """)
    List<ScheduledPaymentResponse> findForSender(long walletId);

    @Query("select p.id from ScheduledPayment p where p.nextOn <= :today and p.id > :afterId order by p.id")
    List<Long> findDue(LocalDate today, long afterId, Limit limit);
}
