package com.qirsh.dto;

import java.util.List;

import com.qirsh.model.WalletStatus;

import io.swagger.v3.oas.annotations.media.Schema;

/** A wallet as an admin sees it. It has no balance on purpose: freezing a wallet doesn't need it. */
public record AdminWalletResponse(
        long id,
        @Schema(description = "The owner's email") String email,
        WalletStatus status,
        @Schema(description = "The newest 100 changes, newest first") List<WalletChangeResponse> history,
        @Schema(description = "Whether there are more changes than these") boolean hasOlder) {
}
