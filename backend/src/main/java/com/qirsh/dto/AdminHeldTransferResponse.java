package com.qirsh.dto;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import com.qirsh.model.HeldStatus;
import com.qirsh.model.HoldReason;

import io.swagger.v3.oas.annotations.media.Schema;

/** A held payment as an admin sees it, with both people and why it waits. */
public record AdminHeldTransferResponse(
        long id,
        @Schema(description = "The sender's email") String from,
        @Schema(description = "The receiver's email") String to,
        @Schema(description = "Whole piasters, always positive", example = "600000") long amount,
        Instant createdAt,
        @Schema(description = "The rules it matched, at least one") List<HoldReason> reasons,
        HeldStatus status) {

    public AdminHeldTransferResponse(long id, String from, String to, long amount, Instant createdAt,
            boolean newRecipient, boolean dailyTotal, HeldStatus status) {
        this(id, from, to, amount, createdAt, Stream.of(HoldReason.values())
                .filter(reason -> reason == HoldReason.NEW_RECIPIENT ? newRecipient : dailyTotal).toList(), status);
    }
}
