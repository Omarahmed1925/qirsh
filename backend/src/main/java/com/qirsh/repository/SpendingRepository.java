package com.qirsh.repository;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import com.qirsh.dto.MonthSpending.Person;
import com.qirsh.model.Transfer;

/** A payment that was reversed counts nowhere, and neither does its reversal. Top-ups and savings jars have no other person. */
public interface SpendingRepository extends Repository<Transfer, Long> {

    @Query("""
            select new com.qirsh.dto.MonthSpending$Person(receiver.email, sum(t.amount))
            from Transfer t join t.to.user receiver
            where t.from.id = :walletId and t.createdAt >= :start and t.createdAt < :end and t.from.user is not null
                and t.reversesTransferId is null
                and not exists (select r.id from Transfer r where r.reversesTransferId = t.id)
            group by receiver.email order by sum(t.amount) desc, receiver.email
            """)
    List<Person> sentTo(long walletId, Instant start, Instant end);

    @Query("""
            select coalesce(sum(t.amount), 0) from Transfer t join t.from.user sender
            where t.to.id = :walletId and t.createdAt >= :start and t.createdAt < :end and t.reversesTransferId is null
                and not exists (select r.id from Transfer r where r.reversesTransferId = t.id)
            """)
    long received(long walletId, Instant start, Instant end);
}
