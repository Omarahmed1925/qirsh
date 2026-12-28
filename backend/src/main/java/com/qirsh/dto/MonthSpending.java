package com.qirsh.dto;

import java.time.YearMonth;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** What someone sent to other people in one month, and got from them. Amounts are whole piasters. */
public record MonthSpending(
        @Schema(type = "string", example = "2026-12") YearMonth month,
        long sent,
        long received,
        @Schema(description = "Whom the most went to, at most 5, the most first") List<Person> people,
        @Schema(description = "What went to everyone else together") long toOthers) {

    public record Person(String email, long amount) {
    }
}
