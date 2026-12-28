package com.qirsh.dto;

import java.time.Instant;

import com.qirsh.model.NotificationKind;

import io.swagger.v3.oas.annotations.media.Schema;

public record NotificationResponse(long id, NotificationKind kind,
        @Schema(description = "The other person's email", nullable = true) String counterparty,
        @Schema(description = "Whole piasters", example = "50000", nullable = true) Long amount,
        Instant createdAt, boolean read) {
}
