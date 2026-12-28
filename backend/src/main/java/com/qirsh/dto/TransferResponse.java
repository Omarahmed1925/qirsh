package com.qirsh.dto;

import java.time.Instant;
import java.util.Map;

import com.qirsh.model.Transfer;
import com.qirsh.model.TransferStatus;
import com.qirsh.model.Wallet;
import com.qirsh.model.WalletType;

import io.swagger.v3.oas.annotations.media.Schema;

/** A transfer as one of its two wallets sees it. */
public record TransferResponse(
        long id,
        Kind kind,
        @Schema(description = "The other person's email. Null for a top-up and a savings jar.", nullable = true) String counterparty,
        @Schema(description = "The savings jar's name. Null for anything else.", nullable = true) String jar,
        @Schema(description = "Whole piasters, always positive", example = "15000") long amount,
        @Schema(description = "What the sender wrote. Null if nothing.", nullable = true) String note,
        String currency,
        TransferStatus status,
        Instant createdAt,
        @Schema(description = "Set when an admin moved an earlier transfer back: that transfer's id.", nullable = true)
        Long reversesTransferId) {

    public enum Kind { SENT, RECEIVED, TOP_UP, TO_JAR, FROM_JAR }

    /** {@code jarNames} has the name of every jar among them. Needs both wallets and their users to be loaded, as {@link TransferRepository#findForWallet} does. */
    public static TransferResponse of(Transfer transfer, long viewerWalletId, Map<Long, String> jarNames) {
        boolean sent = transfer.getFrom().getId() == viewerWalletId;
        Wallet other = sent ? transfer.getTo() : transfer.getFrom();
        if (other.getType() == WalletType.JAR) {
            return of(transfer, sent ? Kind.TO_JAR : Kind.FROM_JAR, null, jarNames.get(other.getId()));
        }
        String email = other.getUser() == null ? null : other.getUser().getEmail();
        return of(transfer, sent ? Kind.SENT : email == null ? Kind.TOP_UP : Kind.RECEIVED, email);
    }

    public static TransferResponse of(Transfer transfer, Kind kind, String counterparty) {
        return of(transfer, kind, counterparty, null);
    }

    private static TransferResponse of(Transfer transfer, Kind kind, String counterparty, String jar) {
        return new TransferResponse(transfer.getId(), kind, counterparty, jar, transfer.getAmount(),
                transfer.getNote(), "EGP", transfer.getStatus(), transfer.getCreatedAt(), transfer.getReversesTransferId());
    }
}
