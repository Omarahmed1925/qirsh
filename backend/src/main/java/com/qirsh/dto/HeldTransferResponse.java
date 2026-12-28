package com.qirsh.dto;

import java.time.Instant;

import com.qirsh.model.HeldStatus;
import com.qirsh.model.HeldTransfer;

import io.swagger.v3.oas.annotations.media.Schema;

/** A held payment as its sender sees it: not why it was held, and not who decided. */
public record HeldTransferResponse(
        @Schema(description = "The held payment's own number, not a transfer's.") long id,
        @Schema(description = "HELD while it waits for a check. DECLINED, CANCELLED and EXPIRED mean that it wasn't "
                + "sent.") HeldStatus status,
        @Schema(description = "The receiver's email") String counterparty,
        @Schema(description = "Whole piasters, always positive", example = "600000") long amount,
        @Schema(description = "What the sender wrote. Null if nothing.", nullable = true) String note,
        String currency,
        Instant createdAt) {

    public HeldTransferResponse(long id, HeldStatus status, String counterparty, long amount, String note,
            Instant createdAt) {
        this(id, status, counterparty, amount, note, "EGP", createdAt);
    }

    public static HeldTransferResponse of(HeldTransfer held, String counterparty) {
        return new HeldTransferResponse(held.getId(), held.getStatus(), counterparty, held.getAmount(),
                held.getNote(), held.getCreatedAt());
    }
}
