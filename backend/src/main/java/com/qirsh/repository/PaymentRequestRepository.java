package com.qirsh.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.model.HeldStatus;
import com.qirsh.model.PaymentRequest;

public interface PaymentRequestRepository extends JpaRepository<PaymentRequest, Long> {

    record Row(PaymentRequest request, HeldStatus held, String counterparty) {
    }

    /** SELECT ... FOR UPDATE. A request is always locked before any wallet. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PaymentRequest r where r.id = :id")
    Optional<PaymentRequest> findByIdForUpdate(long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PaymentRequest r where r.heldTransferId = :heldId")
    Optional<PaymentRequest> findByHeldTransferForUpdate(long heldId);

    /** What others ask of one wallet: open, or ended after a time. Newest first. */
    @Query("""
            select new com.qirsh.repository.PaymentRequestRepository$Row(r, h.status, u.email)
            from PaymentRequest r join Wallet w on w.id = r.requesterWalletId join w.user u
            left join HeldTransfer h on h.id = r.heldTransferId
            where r.payerWalletId = :walletId and (r.endedAt > :endedAfter
                or r.endedAt is null and (r.createdAt > :createdAfter or h.status = com.qirsh.model.HeldStatus.HELD))
            order by r.id desc
            """)
    List<Row> findToPay(long walletId, Instant createdAfter, Instant endedAfter, Limit limit);

    /** What one wallet asks of others. Expired ones show for as long as other ended ones. */
    @Query("""
            select new com.qirsh.repository.PaymentRequestRepository$Row(r, h.status, u.email)
            from PaymentRequest r join Wallet w on w.id = r.payerWalletId join w.user u
            left join HeldTransfer h on h.id = r.heldTransferId
            where r.requesterWalletId = :walletId and (r.endedAt > :endedAfter
                or r.endedAt is null and (r.createdAt > :createdAfter or h.status = com.qirsh.model.HeldStatus.HELD))
            order by r.id desc
            """)
    List<Row> findAsked(long walletId, Instant createdAfter, Instant endedAfter, Limit limit);

    /** Those that one person still asks of another, newest first. */
    @Query("""
            select r from PaymentRequest r where r.requesterWalletId = :requesterId and r.payerWalletId = :payerId
                and r.endedAt is null and r.createdAt > :createdAfter order by r.id desc
            """)
    List<PaymentRequest> findOpen(long requesterId, long payerId, Instant createdAfter);

    /** How often one person asked another after this time, whatever came of it. */
    @Query("""
            select count(r) from PaymentRequest r where r.requesterWalletId = :requesterId and r.payerWalletId = :payerId
                and r.createdAt > :time
            """)
    long countAsked(long requesterId, long payerId, Instant time);

    /** When one person asked for money, newest first. */
    @Query("select r.createdAt from PaymentRequest r where r.requesterWalletId = :requesterId order by r.id desc")
    List<Instant> findTimesAsked(long requesterId, Pageable pageable);
}
