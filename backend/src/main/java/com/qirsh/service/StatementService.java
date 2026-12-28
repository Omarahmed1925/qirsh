package com.qirsh.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.Statement;
import com.qirsh.dto.Statement.Line;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Direction;
import com.qirsh.model.Language;
import com.qirsh.repository.StatementRepository;
import com.qirsh.repository.StatementRepository.Entry;
import com.qirsh.util.Words;

/** Works out statements from the ledger. It only reads, and it never waits for a transfer. */
@Service
public class StatementService {

    /** Everyone's months start and end in Cairo, so a statement is the same whoever makes it, and wherever. */
    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    /** A file is made in memory, so this and the limit on files at once decide how much memory statements can use. */
    static final int MOST_LINES = 10_000;

    private final StatementRepository entries;

    StatementService(StatementRepository entries) {
        this.entries = entries;
    }

    /** From the month of the first entry to the current one, newest first. Empty when nothing has ever moved. */
    public List<YearMonth> months(long walletId) {
        List<YearMonth> months = new ArrayList<>();
        entries.firstEntryAt(walletId).map(StatementService::monthOf).ifPresent(first -> {
            for (YearMonth month = YearMonth.now(CAIRO); !month.isBefore(first); month = month.minusMonths(1)) {
                months.add(month);
            }
        });
        return months;
    }

    /** All queries see the same moment, so a transfer made meanwhile can't be missing from one and counted in another. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Statement statement(long walletId, String email, YearMonth month, Language language) {
        LocalDate today = LocalDate.now(CAIRO);
        YearMonth current = YearMonth.from(today);
        YearMonth first = entries.firstEntryAt(walletId).map(StatementService::monthOf).orElse(null);
        if (first == null || month.isBefore(first) || month.isAfter(current)) {
            throw ApiException.notFound("STATEMENT_NOT_FOUND", "There's no statement for this month.");
        }
        Instant start = month.atDay(1).atStartOfDay(CAIRO).toInstant();
        Instant end = month.plusMonths(1).atDay(1).atStartOfDay(CAIRO).toInstant();

        if (entries.countEntries(walletId, start, end) > MOST_LINES) {
            throw ApiException.unprocessable("STATEMENT_TOO_LONG",
                    "This month has more than 10,000 transfers, which is too many for one file.");
        }

        long opening = entries.balanceBefore(walletId, start);
        long balance = opening;
        List<Line> lines = new ArrayList<>();
        for (Entry entry : entries.entries(walletId, start, end)) {
            boolean in = entry.direction() == Direction.CREDIT;
            balance = in ? Math.addExact(balance, entry.amount()) : Math.subtractExact(balance, entry.amount());
            lines.add(new Line(entry.createdAt().atZone(CAIRO).toLocalDateTime(), describe(entry).in(language),
                    in ? entry.amount() : 0, in ? 0 : entry.amount(), balance));
        }
        boolean soFar = month.equals(current);
        return new Statement(email, month, soFar ? today : month.atEndOfMonth(), soFar, opening, lines, language);
    }

    private static YearMonth monthOf(Instant time) {
        return YearMonth.from(time.atZone(CAIRO));
    }

    /** The words the app's activity list uses for the same transfer. */
    private static Words describe(Entry entry) {
        boolean in = entry.direction() == Direction.CREDIT;
        String other = entry.otherEmail();
        if (entry.isJar()) {
            return in ? Words.of("From a savings jar", "من حصالة") : Words.of("To a savings jar", "إلى حصالة");
        }
        if (entry.isReversal()) {
            // The money went back, so whoever gets it now had paid it before.
            if (other == null) {
                return Words.of("Reversal: added money", "استرجاع: مبلغ مُضاف");
            }
            return (in ? Words.of("Reversal: payment to %s", "استرجاع: دفعة إلى %s")
                    : Words.of("Reversal: payment from %s", "استرجاع: دفعة من %s")).with(other);
        }
        if (other == null) {
            return Words.of("Added money", "إضافة مال");
        }
        return (in ? Words.of("From %s", "من %s") : Words.of("To %s", "إلى %s")).with(other);
    }
}
