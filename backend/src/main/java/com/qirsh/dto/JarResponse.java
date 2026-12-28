package com.qirsh.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** A savings jar and what is in it. */
public record JarResponse(long id, String name,
        @Schema(description = "Whole piasters", example = "14000") long balance,
        @Schema(description = "What the owner wants to save, in piasters, or null", example = "500000") Long goal, Instant createdAt) {
}
