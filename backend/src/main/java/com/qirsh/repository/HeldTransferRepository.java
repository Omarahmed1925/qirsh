package com.qirsh.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.AdminHeldTransferResponse;
import com.qirsh.dto.HeldTransferResponse;
import com.qirsh.model.HeldStatus;
import com.qirsh.model.HeldTransfer;

import jakarta.persistence.LockModeType;

public interface HeldTransferRepository extends JpaRepository<HeldTransfer, Long> {

    /** Reads emails only, so it never loads a wallet. */
    String FOR_ADMIN = """
            select new com.qirsh.dto.AdminHeldTransferResponse(h.id, sender.email, receiver.email, h.amount,
                h.createdAt, h.newRecipient, h.dailyTotal, h.status)
            from HeldTransfer h
            join Wallet f on f.id = h.fromWalletId join f.user sender
            join Wallet r on r.id = h.toWalletId join r.user receiver
            """;

    Optional<HeldTransfer> findByIdempotencyKey(UUID idempotencyKey);

    long countByFromWalletIdAndStatus(long fromWalletId, HeldStatus status);

    /** SELECT ... FOR UPDATE: another admin who decides about this payment waits until our transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from HeldTransfer h where h.id = :id")
    Optional<HeldTransfer> findByIdForUpdate(long id);

    /** What one wallet sent that still waits, or was declined or expired after this time. Newest first. */
    @Query("""
            select new com.qirsh.dto.HeldTransferResponse(h.id, h.status, receiver.email, h.amount, h.note,
                h.createdAt)
            from HeldTransfer h
            join Wallet r on r.id = h.toWalletId join r.user receiver
            where h.fromWalletId = :walletId and (h.status = com.qirsh.model.HeldStatus.HELD
                or h.status in (com.qirsh.model.HeldStatus.DECLINED, com.qirsh.model.HeldStatus.EXPIRED)
                    and h.decidedAt > :endedAfter)
            order by h.id desc
            """)
    Slice<HeldTransferResponse> findForSender(long walletId, Instant endedAfter, Pageable pageable);

    /** One held payment, as its sender sees it. */
    @Query("""
            select new com.qirsh.dto.HeldTransferResponse(h.id, h.status, receiver.email, h.amount, h.note,
                h.createdAt)
            from HeldTransfer h
            join Wallet r on r.id = h.toWalletId join r.user receiver
            where h.id = :id
            """)
    HeldTransferResponse getForSender(long id);

    /** Everyone's payments that wait, oldest first. */
    @Query(value = FOR_ADMIN + "where h.status = com.qirsh.model.HeldStatus.HELD order by h.id",
            countQuery = "select count(h) from HeldTransfer h where h.status = com.qirsh.model.HeldStatus.HELD")
    Page<AdminHeldTransferResponse> findWaiting(Pageable pageable);

    @Query(FOR_ADMIN + "where h.id = :id")
    AdminHeldTransferResponse getForAdmin(long id);
}
