package com.qirsh.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.AdminTransferResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Transfer;
import com.qirsh.model.User;
import com.qirsh.repository.TransferRepository;
import com.qirsh.repository.UserRepository;
import com.qirsh.repository.WalletRepository;

/** Undoes a transfer by making a new one the other way, so the history stays as it was. */
@Service
public class ReversalService {

    private final TransferService service;
    private final TransferRepository transfers;
    private final WalletRepository wallets;
    private final UserRepository users;

    ReversalService(TransferService service, TransferRepository transfers, WalletRepository wallets,
            UserRepository users) {
        this.service = service;
        this.transfers = transfers;
        this.wallets = wallets;
        this.users = users;
    }

    /** Moves the full amount back. It is one transaction: the money moves and the link is stored, or neither. */
    @Transactional
    public AdminTransferResponse reverse(long transferId, long adminId) {
        // Of two reversals of one transfer, the second waits here and then finds the first. Payments never lock a
        // transfer, and every reversal locks its transfer before any wallet, so this can't cause a deadlock.
        Transfer first = transfers.findByIdForUpdate(transferId).orElseThrow(
                () -> ApiException.notFound("TRANSFER_NOT_FOUND", "This transfer doesn't exist."));
        if (first.getReversesTransferId() != null) {
            throw ApiException.unprocessable("IS_A_REVERSAL", "This is a reversal, so it can't be reversed.");
        }
        if (transfers.existsByReversesTransferId(transferId)) {
            throw ApiException.conflict("ALREADY_REVERSED",
                    "This transfer was already reversed, so nothing more was moved.");
        }
        // Only ids: getId on a wallet that isn't loaded doesn't load it. Anything else would read the balance before
        // the wallet is locked.
        long sender = first.getFrom().getId();
        long receiver = first.getTo().getId();
        long own = wallets.findIdByUserId(adminId).orElse(-1L);
        if (own == sender || own == receiver) {
            throw ApiException.unprocessable("OWN_TRANSFER", "You can't reverse your own transfer. Ask another admin.");
        }

        Transfer reversal;
        try {
            // A random key: with one that can be guessed, a user could take it first and block the reversal.
            // It ignores a freeze. Otherwise an admin would have to unfreeze a thief's wallet first, and the thief
            // could spend the money before it goes back.
            reversal = service.transfer(receiver, sender, first.getAmount(), UUID.randomUUID(), true);
        } catch (ApiException e) {
            throw forAdmin(e, first);
        }
        User admin = users.findById(adminId).orElseThrow();
        reversal.markAsReversalOf(first, admin);
        return new AdminTransferResponse(reversal.getId(), emailOf(first.getTo().getUser()),
                emailOf(first.getFrom().getUser()), reversal.getAmount(), reversal.getCreatedAt(),
                transferId, admin.getEmail(), null);
    }

    /** The transfer's own messages speak to the person who sends the money, which isn't the admin. */
    private static ApiException forAdmin(ApiException refusal, Transfer first) {
        String message = switch (refusal.getCode()) {
            // Only a person can run out: the system wallet pays any amount.
            case "INSUFFICIENT_BALANCE" -> first.getTo().getUser().getEmail()
                    + " doesn't have enough money left, so nothing was moved.";
            default -> refusal.getMessage();
        };
        return new ApiException(refusal.getStatus(), refusal.getCode(), message);
    }

    /** Null for the system wallet, which has no user. */
    private static String emailOf(User user) {
        return user == null ? null : user.getEmail();
    }
}
