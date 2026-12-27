package com.qirsh.dto;

import java.time.Instant;

import com.qirsh.model.WalletStatus;

import io.swagger.v3.oas.annotations.media.Schema;

/** One freeze or unfreeze of a wallet. Only for admins. */
public record WalletChangeResponse(
        long id,
        @Schema(description = "What the wallet became") WalletStatus status,
        String reason,
        @Schema(description = "The email of the admin who did it") String admin,
        Instant createdAt) {
}
