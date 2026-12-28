package com.qirsh.service;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;

import com.qirsh.dto.Statement;
import com.qirsh.dto.Statement.Line;
import com.qirsh.util.Words;

/** A statement for spreadsheets: a header, then one row per transfer, as RFC 4180 describes. */
public final class StatementCsv {

    private static final DateTimeFormatter DATE_AND_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd,HH:mm");

    /** The Arabic one starts with a byte order mark: without it, Excel shows Arabic as nonsense. */
    private static final Words HEADER = Words.of("Date,Time,Description,Money in (EGP),Money out (EGP),Balance (EGP)",
            "\ufeffالتاريخ,الوقت,الوصف,المبلغ الداخل (ج.م),المبلغ الخارج (ج.م),الرصيد (ج.م)");

    private StatementCsv() {
    }

    public static byte[] write(Statement statement) {
        var csv = new StringBuilder(HEADER.in(statement.language())).append("\r\n");
        for (Line line : statement.lines()) {
            csv.append(DATE_AND_TIME.format(line.time())).append(',')
                    .append(text(line.description())).append(',')
                    .append(line.in() == 0 ? "" : amount(line.in())).append(',')
                    .append(line.out() == 0 ? "" : amount(line.out())).append(',')
                    .append(amount(line.balance())).append("\r\n");
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A spreadsheet runs a cell that starts with =, +, - or @ as a formula. No description does: each starts with a
     * word of ours, and quotes keep an odd address from starting a cell of its own.
     */
    private static String text(String description) {
        return description.matches("[^\",\r\n]*") ? description : '"' + description.replace("\"", "\"\"") + '"';
    }

    /** 125075 → "1250.75" */
    private static String amount(long piasters) {
        return (piasters < 0 ? "-" : "") + "%d.%02d".formatted(Math.abs(piasters / 100), Math.abs(piasters % 100));
    }
}
