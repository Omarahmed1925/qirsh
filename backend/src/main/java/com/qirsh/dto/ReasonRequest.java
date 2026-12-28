package com.qirsh.dto;

import org.hibernate.validator.constraints.CodePointLength;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** Why an admin freezes or unfreezes a wallet, or reverses a transfer, without the space around it. */
public record ReasonRequest(
        @Schema(description = "Only admins see it, but for a reversal, the person who loses the money gets it by email",
                example = "Reported stolen by phone")
        @NotNull(message = ReasonRequest.EMPTY)
        @Pattern(regexp = ReasonRequest.HAS_A_VISIBLE_CHARACTER, message = ReasonRequest.EMPTY)
        @Pattern(regexp = ReasonRequest.NO_CONTROL_CHARACTERS,
                message = "Use plain text, without tabs or line breaks.")
        @CodePointLength(max = 500, message = "Use at most 500 characters.") String reason) {

    static final String EMPTY = "Enter a reason.";
    /** Not only spaces or characters without a shape, such as U+200B. */
    static final String HAS_A_VISIBLE_CHARACTER = "(?s).*[^\\p{Z}\\p{Cc}\\p{Cf}\\p{Cs}].*";
    /** Nor half of a surrogate pair, which can't be stored as text. An empty reason has a better message. */
    public static final String NO_CONTROL_CHARACTERS = "[^\\p{Cc}\\p{Cs}]*";

    public ReasonRequest {
        reason = reason == null ? null : reason.strip();
    }
}
