package com.qirsh.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import com.qirsh.dto.AdminTransferResponse;
import com.qirsh.model.Transfer;

import jakarta.persistence.LockModeType;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    Optional<Transfer> findByIdempotencyKey(UUID idempotencyKey);

    /** Newest first. Wallets and users are fetched here so the list costs one query, not one per row. */
    @Query(value = """
            select t from Transfer t
            join fetch t.from f left join fetch f.user
            join fetch t.to r left join fetch r.user
            where f.id = :walletId or r.id = :walletId
            order by t.id desc
            """,
            countQuery = "select count(t) from Transfer t where t.from.id = :walletId or t.to.id = :walletId")
    Page<Transfer> findForWallet(long walletId, Pageable pageable);

    /** Newest first. An empty email means everyone's transfers. */
    @Query(value = """
            select new com.qirsh.dto.AdminTransferResponse(t.id, sender.email, receiver.email, t.amount,
                t.createdAt, t.reversesTransferId, admin.email, t.reversalReason, reversal.id,
                case when sender is null and t.from.type = com.qirsh.model.WalletType.JAR
                    or receiver is null and t.to.type = com.qirsh.model.WalletType.JAR then true else false end)
            from Transfer t
            left join t.from.user sender
            left join t.to.user receiver
            left join t.reversedBy admin
            left join Transfer reversal on reversal.reversesTransferId = t.id
            where :email = '' or sender.email = :email or receiver.email = :email
            order by t.id desc
            """,
            countQuery = """
            select count(t) from Transfer t left join t.from.user sender left join t.to.user receiver
            where :email = '' or sender.email = :email or receiver.email = :email
            """)
    Page<AdminTransferResponse> findForAdmin(String email, Pageable pageable);

    /** SELECT ... FOR UPDATE: anyone else who wants to reverse this transfer waits until our transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Transfer t where t.id = :id")
    Optional<Transfer> findByIdForUpdate(long id);

    boolean existsByReversesTransferId(long transferId);

    /** Whom one wallet paid at least twice after this time, most often first. A payment that was reversed doesn't count. */
    @Query("""
            select receiver.email from Transfer t join t.to.user receiver
            where t.from.id = :fromId and t.createdAt > :time and t.reversesTransferId is null
                and not exists (select r.id from Transfer r where r.reversesTransferId = t.id)
            group by receiver.email having count(t) > 1
            order by count(t) desc, max(t.id) desc
            """)
    List<String> findPaidOften(long fromId, Instant time, Limit limit);

    /** When one wallet paid, newest first. Without reversals, which nobody chose to send, and savings jars. */
    @Query("""
            select t.createdAt from Transfer t where t.from.id = :fromId and t.reversesTransferId is null
                and t.to.type <> com.qirsh.model.WalletType.JAR order by t.id desc
            """)
    List<Instant> findTimesSent(long fromId, Pageable pageable);

    /** In whole piasters. */
    interface AmountsSent {
        long getTotal();

        long getToRecipient();
    }

    /**
     * What one wallet paid after this time, to everyone and to one recipient. Without reversals, which nobody chose to
     * send, without payments that an admin released, which were checked already, and without the person's own savings jars.
     */
    @Query("""
            select coalesce(sum(t.amount), 0) as total,
                coalesce(sum(case when t.to.id = :toId then t.amount end), 0) as toRecipient
            from Transfer t
            where t.from.id = :fromId and t.createdAt > :time and t.reversesTransferId is null
                and t.to.type <> com.qirsh.model.WalletType.JAR
                and not exists (select h.id from HeldTransfer h where h.transferId = t.id)
            """)
    AmountsSent sumSentAfter(Instant time, long fromId, long toId);

    /**
     * Whether one wallet had paid another by this time. A released payment counts here. A reversal doesn't, and neither does
     * a payment that was reversed: it may have gone to a thief.
     */
    @Query("""
            select count(t) > 0 from Transfer t
            where t.from.id = :fromId and t.to.id = :toId and t.createdAt <= :time and t.reversesTransferId is null
                and not exists (select r.id from Transfer r where r.reversesTransferId = t.id)
            """)
    boolean hasPaidUntil(Instant time, long fromId, long toId);
}
