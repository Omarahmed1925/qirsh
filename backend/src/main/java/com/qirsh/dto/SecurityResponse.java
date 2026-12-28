package com.qirsh.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

public record SecurityResponse(
        @Schema(description = "Whether a login needs a code from an authenticator app") boolean twoStep,
        @Schema(description = "How many recovery codes still work") int recoveryCodesLeft,
        List<OpenLogin> logins) {

    public record OpenLogin(UUID id, @Schema(example = "Firefox on Windows") String device, Instant createdAt,
            @Schema(description = "The login that asks") boolean current) {
    }
}
