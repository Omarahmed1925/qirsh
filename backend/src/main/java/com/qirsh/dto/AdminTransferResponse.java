package com.qirsh.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** A transfer as an admin sees it, with both people. */
public record AdminTransferResponse(
        long id,
        @Schema(description = "The sender's email. Null for a top-up and for a savings jar.", nullable = true) String from,
        @Schema(description = "The receiver's email. Null when a top-up was reversed and for a savings jar.", nullable = true) String to,
        @Schema(description = "Whole piasters, always positive", example = "15000") long amount,
        Instant createdAt,
        @Schema(description = "On a reversal: the transfer it moved back.", nullable = true) Long reversesTransferId,
        @Schema(description = "On a reversal: the email of the admin who made it.", nullable = true) String admin,
        @Schema(description = "On a reversal: why. Null on the oldest ones.", nullable = true) String reason,
        @Schema(description = "On a transfer that was reversed: the reversal.", nullable = true) Long reversalId,
        @Schema(description = "Whether one side is the other's own savings jar. It can't be reversed.") boolean jar) {
}
