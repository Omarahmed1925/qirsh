package com.qirsh.service;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.config.ReviewConfig.ReviewLimits;
import com.qirsh.dto.AdminHeldTransferResponse;
import com.qirsh.dto.HeldTransferResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.HeldStatus;
import com.qirsh.model.HeldTransfer;
import com.qirsh.model.HoldReason;
import com.qirsh.model.NotificationKind;
import com.qirsh.model.Transfer;
import com.qirsh.model.Wallet;
import com.qirsh.repository.HeldTransferRepository;
import com.qirsh.repository.PaymentRequestRepository;
import com.qirsh.repository.TransferRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.util.WaitTime;

/**
 * People's payments. An unusual one waits until an admin releases or declines it. Money still moves only in
 * {@link TransferService}, which knows nothing about this: top-ups and reversals go there directly and are never held.
 */
@Service
public class HeldTransferService {

    /** How far back the rules look, and how long someone is new after the first payment to them. */
    private static final Duration WINDOW = Duration.ofHours(24);
    private static final Duration ENDED_SHOWS_FOR = Duration.ofDays(7);
    /** Held money isn't reserved, so without this, one person could fill the admins' list. */
    private static final int MOST_WAITING = 5;
    /** The longest list a sender gets. */
    private static final int MOST_FOR_SENDER = 50;

    /** What became of a payment: the transfer if the money moved, otherwise the payment that waits or ended without moving any. */
    public record Sent(Transfer transfer, HeldTransfer held) {
    }

    private final TransferService service;
    private final HeldTransferRepository heldTransfers;
    private final TransferRepository transfers;
    private final WalletRepository wallets;
    private final PaymentRequestRepository requests;
    private final ReviewLimits limits;
    private final NotificationService notifications;

    HeldTransferService(TransferService service, HeldTransferRepository heldTransfers, TransferRepository transfers,
            WalletRepository wallets, PaymentRequestRepository requests, ReviewLimits limits,
            NotificationService notifications) {
        this.service = service;
        this.heldTransfers = heldTransfers;
        this.transfers = transfers;
        this.wallets = wallets;
        this.requests = requests;
        this.limits = limits;
        this.notifications = notifications;
    }

    /** Moves the money, or holds the payment if it is unusual. The same key again gives what became of the first one. */
    @Transactional
    public Sent send(long fromId, long toId, long amount, UUID idempotencyKey, String note) {
        if (amount <= 0 || fromId == toId) {
            return moved(service.transfer(fromId, toId, amount, idempotencyKey)); // refuses it
        }
        // The locks transfer() takes, in the same order. Without them, two payments at once could each be below a limit
        // and together above it, and two copies of one request could both be held.
        Wallet lower = lock(Math.min(fromId, toId));
        Wallet higher = lock(Math.max(fromId, toId));
        Wallet from = lower.getId() == fromId ? lower : higher;
        Wallet to = from == lower ? higher : lower;

        var previous = heldTransfers.findByIdempotencyKey(idempotencyKey);
        if (previous.isPresent()) {
            HeldTransfer held = previous.get();
            if (!held.matches(fromId, toId, amount)) {
                throw ApiException.idempotencyKeyReused();
            }
            return held.getStatus() == HeldStatus.RELEASED
                    ? moved(transfers.findById(held.getTransferId()).orElseThrow()) : new Sent(null, held);
        }
        // A payment that already went through isn't checked again: transfer() returns it.
        if (transfers.findByIdempotencyKey(idempotencyKey).isEmpty()) {
            TransferService.requireAllowed(from, to, amount, false); // a freeze stops it too
            requireNotTooMany(fromId);
            Set<HoldReason> reasons = reasonsToHold(fromId, toId, amount);
            if (!reasons.isEmpty()) {
                // The lock on the sender's wallet makes their other payments wait, so this can't change before we save.
                if (heldTransfers.countByFromWalletIdAndStatus(fromId, HeldStatus.HELD) >= MOST_WAITING) {
                    throw ApiException.unprocessable("TOO_MANY_WAITING", "You already have " + MOST_WAITING
                            + " payments waiting for a check. Try again when one has been decided.");
                }
                return new Sent(null, heldTransfers.save(
                        new HeldTransfer(fromId, toId, amount, idempotencyKey, note, reasons)));
            }
        }
        return moved(service.transfer(fromId, toId, amount, idempotencyKey, note, false));
    }

    /**
     * Without this, someone could send thousands of tiny payments. The person who gets them could no longer read their
     * activity, or download a statement.
     */
    private void requireNotTooMany(long fromId) {
        requireRoom(fromId, limits.mostPerMinute(), Duration.ofMinutes(1), "a minute");
        requireRoom(fromId, limits.mostPerDay(), Duration.ofDays(1), "24 hours");
    }

    private void requireRoom(long fromId, int most, Duration window, String windowInWords) {
        // The payment that has to be older than the window before there is room for one more.
        var times = transfers.findTimesSent(fromId, PageRequest.of(most - 1, 1));
        Duration wait = times.isEmpty() ? Duration.ZERO : Duration.between(Instant.now().minus(window), times.getFirst());
        if (wait.isPositive()) {
            throw ApiException.tooManyRequests("TOO_MANY_PAYMENTS", "You sent " + most + " payments in " + windowInWords
                    + ", which is the most. Try again in " + WaitTime.inWords(wait) + ".", WaitTime.seconds(wait));
        }
    }

    /** Payments that an admin released don't count towards the amounts, and neither do reversals. */
    private Set<HoldReason> reasonsToHold(long fromId, long toId, long amount) {
        Instant dayAgo = Instant.now().minus(WINDOW);
        var sent = transfers.sumSentAfter(dayAgo, fromId, toId);
        Set<HoldReason> reasons = EnumSet.noneOf(HoldReason.class);
        // Someone who wasn't paid before that has got everything since then, so the same sum is enough.
        if (sent.getToRecipient() + amount > limits.newRecipientLimit()
                && !transfers.hasPaidUntil(dayAgo, fromId, toId)) {
            reasons.add(HoldReason.NEW_RECIPIENT);
        }
        if (sent.getTotal() + amount > limits.dailyLimit()) {
            reasons.add(HoldReason.DAILY_TOTAL);
        }
        return reasons;
    }

    /** Moves the money now. It is one transaction: the money moves and the decision is stored, or neither. */
    @Transactional
    public AdminHeldTransferResponse release(long heldId, long adminId) {
        HeldTransfer held = lockUndecided(heldId, adminId);
        // Before the wallets, as when a request is paid, so the two can't cause a deadlock.
        var request = requests.findByHeldTransferForUpdate(heldId);
        Transfer transfer;
        try {
            // A random key: the sender chose the held payment's key, and could have used it for a top-up since.
            transfer = service.transfer(held.getFromWalletId(), held.getToWalletId(), held.getAmount(),
                    UUID.randomUUID(), held.getNote(), false);
        } catch (ApiException e) {
            throw forAdmin(e, heldId);
        }
        held.release(transfer, adminId);
        request.ifPresent(r -> r.paidWith(transfer));
        notifications.add(held.getFromWalletId(), NotificationKind.HELD_RELEASED, held.getToWalletId(), held.getAmount());
        return heldTransfers.getForAdmin(heldId);
    }

    /** Moves nothing, so it needs no wallet and works while one is frozen. */
    @Transactional
    public AdminHeldTransferResponse decline(long heldId, long adminId) {
        HeldTransfer held = lockUndecided(heldId, adminId);
        held.decline(adminId);
        notifications.add(held.getFromWalletId(), NotificationKind.HELD_DECLINED, held.getToWalletId(), held.getAmount());
        return heldTransfers.getForAdmin(heldId);
    }

    /** For the sender. Cancelling twice is fine: the answer to the first may have been lost. Works while frozen. */
    @Transactional
    public HeldTransferResponse cancel(long heldId, long walletId) {
        // Someone else's payment looks like none, so nobody can find out which numbers exist.
        HeldTransfer held = heldTransfers.findByIdForUpdate(heldId).filter(h -> h.getFromWalletId() == walletId)
                .orElseThrow(HeldTransferService::notFound);
        switch (held.getStatus()) {
            case HELD -> held.cancel();
            case CANCELLED -> { }
            case RELEASED -> throw ApiException.conflict("ALREADY_DECIDED",
                    "This payment was just released, so it was sent.");
            default -> throw ApiException.conflict("ALREADY_DECIDED", "This payment had already ended. No money moved.");
        }
        return heldTransfers.getForSender(heldId);
    }

    @Transactional(readOnly = true)
    public Slice<HeldTransferResponse> listForSender(long walletId) {
        return heldTransfers.findForSender(walletId, Instant.now().minus(ENDED_SHOWS_FOR),
                PageRequest.of(0, MOST_FOR_SENDER));
    }

    @Transactional(readOnly = true)
    public Page<AdminHeldTransferResponse> listWaiting(int page, int size) {
        return heldTransfers.findWaiting(PageRequest.of(page, size));
    }

    /**
     * Of two decisions about one payment, the second waits here and then finds the first. Sending never locks a held
     * payment, and a release locks it before any wallet, so this can't cause a deadlock.
     */
    private HeldTransfer lockUndecided(long heldId, long adminId) {
        HeldTransfer held = heldTransfers.findByIdForUpdate(heldId).orElseThrow(HeldTransferService::notFound);
        if (held.getStatus() == HeldStatus.CANCELLED || held.getStatus() == HeldStatus.EXPIRED) {
            throw ApiException.conflict("ALREADY_DECIDED", held.getStatus() == HeldStatus.CANCELLED
                    ? "The sender cancelled this payment, so nothing was done."
                    : "This payment waited too long and ended, so nothing was done.");
        }
        if (held.getStatus() != HeldStatus.HELD) {
            throw ApiException.conflict("ALREADY_DECIDED",
                    "Someone already decided about this payment, so nothing more was done.");
        }
        long own = wallets.findIdByUserId(adminId).orElse(-1L);
        if (own == held.getFromWalletId() || own == held.getToWalletId()) {
            throw ApiException.unprocessable("OWN_TRANSFER",
                    "You can't decide about your own payment. Ask another admin.");
        }
        return held;
    }

    /** The transfer's own messages speak to the sender, who isn't the admin. */
    private ApiException forAdmin(ApiException refusal, long heldId) {
        String message = switch (refusal.getCode()) {
            case "INSUFFICIENT_BALANCE" -> heldTransfers.getForAdmin(heldId).from()
                    + " doesn't have enough money now, so nothing was moved. It's still waiting.";
            case "WALLET_FROZEN", "RECIPIENT_UNAVAILABLE" ->
                "One of these wallets is frozen, so nothing was moved. It's still waiting.";
            default -> refusal.getMessage();
        };
        return new ApiException(refusal.getStatus(), refusal.getCode(), message);
    }

    private Wallet lock(long walletId) {
        return wallets.findByIdForUpdate(walletId)
                .orElseThrow(() -> ApiException.notFound("WALLET_NOT_FOUND", "This wallet doesn't exist."));
    }

    private static ApiException notFound() {
        return ApiException.notFound("HELD_TRANSFER_NOT_FOUND", "This held payment doesn't exist.");
    }

    private static Sent moved(Transfer transfer) {
        return new Sent(transfer, null);
    }
}
