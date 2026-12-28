package com.qirsh.service;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.IntStream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.MonthSpending;
import com.qirsh.dto.MonthSpending.Person;
import com.qirsh.repository.SpendingRepository;

/** Where someone's money went. It only reads. */
@Service
public class SpendingService {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo"); // as in statements
    private static final int MONTHS = 6;
    private static final int MOST_PEOPLE = 5;

    private final SpendingRepository transfers;

    SpendingService(SpendingRepository transfers) {
        this.transfers = transfers;
    }

    /** The last 6 months, newest first. All queries see the same moment, so the numbers fit together. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<MonthSpending> lastMonths(long walletId) {
        YearMonth now = YearMonth.now(CAIRO);
        return IntStream.range(0, MONTHS).mapToObj(now::minusMonths).map(m -> of(walletId, m)).toList();
    }

    private MonthSpending of(long walletId, YearMonth month) {
        Instant start = startOf(month), end = startOf(month.plusMonths(1));
        List<Person> all = transfers.sentTo(walletId, start, end);
        List<Person> most = all.stream().limit(MOST_PEOPLE).toList();
        long sent = all.stream().mapToLong(Person::amount).sum();
        return new MonthSpending(month, sent, transfers.received(walletId, start, end), most,
                sent - most.stream().mapToLong(Person::amount).sum());
    }

    private static Instant startOf(YearMonth month) {
        return month.atDay(1).atStartOfDay(CAIRO).toInstant();
    }
}
