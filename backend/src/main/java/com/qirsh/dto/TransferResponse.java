package com.qirsh.dto;

import java.time.Instant;

import com.qirsh.model.Transfer;
import com.qirsh.model.TransferStatus;
import com.qirsh.model.Wallet;

import io.swagger.v3.oas.annotations.media.Schema;

/** A transfer as one of its two wallets sees it. */
public record TransferResponse(
        long id,
        Kind kind,
        @Schema(description = "The other person's email. Null for a top-up.", nullable = true) String counterparty,
        @Schema(description = "Whole piasters, always positive", example = "15000") long amount,
        @Schema(description = "What the sender wrote. Null if nothing.", nullable = true) String note,
        String currency,
        TransferStatus status,
        Instant createdAt,
        @Schema(description = "Set when an admin moved an earlier transfer back: that transfer's id.", nullable = true)
        Long reversesTransferId) {

    public enum Kind { SENT, RECEIVED, TOP_UP }

    /** Needs both wallets and their users to be loaded, as {@link TransferRepository#findForWallet} does. */
    public static TransferResponse of(Transfer transfer, long viewerWalletId) {
        boolean sent = transfer.getFrom().getId() == viewerWalletId;
        Wallet other = sent ? transfer.getTo() : transfer.getFrom();
        String email = other.getUser() == null ? null : other.getUser().getEmail();
        return of(transfer, sent ? Kind.SENT : email == null ? Kind.TOP_UP : Kind.RECEIVED, email);
    }

    public static TransferResponse of(Transfer transfer, Kind kind, String counterparty) {
        return new TransferResponse(transfer.getId(), kind, counterparty, transfer.getAmount(),
                transfer.getNote(), "EGP", transfer.getStatus(), transfer.getCreatedAt(), transfer.getReversesTransferId());
    }
}
