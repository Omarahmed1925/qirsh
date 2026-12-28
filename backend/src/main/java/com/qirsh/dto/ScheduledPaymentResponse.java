package com.qirsh.dto;

import java.time.LocalDate;

import com.qirsh.model.Repeats;

import io.swagger.v3.oas.annotations.media.Schema;

public record ScheduledPaymentResponse(
        long id,
        @Schema(description = "The email of the person who gets it") String counterparty,
        @Schema(description = "Whole piasters", example = "50000") long amount,
        @Schema(nullable = true) String note,
        Repeats repeats,
        @Schema(description = "The next day it is paid, in Cairo") LocalDate nextOn,
        @Schema(description = "The last day it couldn't be paid. The owner got an email that says why.", nullable = true)
        LocalDate lastMissedOn) {
}
