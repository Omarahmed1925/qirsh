package com.qirsh.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.qirsh.model.Direction;
import com.qirsh.model.LedgerEntry;

/**
 * Reads the ledger for statements. An entry exists only when money moved, so it is the entries that count here and
 * not the status of their transfers. Everything comes back as plain values: no {@code Wallet} is ever loaded.
 */
public interface StatementRepository extends Repository<LedgerEntry, Long> {

    /** {@code otherEmail} is null when the other side is the system wallet or a savings jar. */
    record Entry(Instant createdAt, Direction direction, long amount, String otherEmail, boolean isReversal, boolean isJar) {
    }

    @Query("select min(e.createdAt) from LedgerEntry e where e.wallet.id = :walletId")
    Optional<Instant> firstEntryAt(long walletId);

    @Query("""
            select coalesce(sum(
                case e.direction when com.qirsh.model.Direction.CREDIT then e.amount else -e.amount end), 0)
            from LedgerEntry e where e.wallet.id = :walletId and e.createdAt < :time
            """)
    long balanceBefore(long walletId, Instant time);

    @Query("""
            select count(e) from LedgerEntry e
            where e.wallet.id = :walletId and e.createdAt >= :start and e.createdAt < :end
            """)
    long countEntries(long walletId, Instant start, Instant end);

    @Query("""
            select new com.qirsh.repository.StatementRepository$Entry(e.createdAt, e.direction, e.amount, u.email,
                case when t.reversesTransferId is null then false else true end,
                case when other.type = com.qirsh.model.WalletType.JAR then true else false end)
            from LedgerEntry e join e.transfer t
            join Wallet other on other.id = case when t.from.id = :walletId then t.to.id else t.from.id end
            left join other.user u
            where e.wallet.id = :walletId and e.createdAt >= :start and e.createdAt < :end
            order by e.createdAt, e.id
            """)
    List<Entry> entries(long walletId, Instant start, Instant end);
}
