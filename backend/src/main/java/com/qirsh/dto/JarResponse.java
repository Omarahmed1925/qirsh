package com.qirsh.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** A savings jar and what is in it. */
public record JarResponse(long id, String name,
        @Schema(description = "Whole piasters", example = "14000") long balance, Instant createdAt) {
}
