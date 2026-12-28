package com.qirsh.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.dto.PaymentRequestResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.HeldStatus;
import com.qirsh.model.HeldTransfer;
import com.qirsh.model.NotificationKind;
import com.qirsh.model.PaymentRequest;
import com.qirsh.model.RequestStatus;
import com.qirsh.repository.HeldTransferRepository;
import com.qirsh.repository.PaymentRequestRepository;
import com.qirsh.repository.PaymentRequestRepository.Row;
import com.qirsh.repository.TransferRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.HeldTransferService.Sent;
import com.qirsh.util.WaitTime;
import com.qirsh.util.Words;

/** People ask each other for money. Paying one is a normal payment, with the same checks as any other. */
@Service
public class PaymentRequestService {

    private static final Duration OPEN_FOR = Duration.ofDays(30);
    private static final Duration ENDED_SHOWS_FOR = Duration.ofDays(7);
    /** Each request sends an email, so nobody may send many, and still fewer to one person. */
    static final int MOST_PER_DAY = 20;
    static final int MOST_OPEN_TO_ONE = 3;
    /** Also those that were declined or taken back, or someone could ask, take it back and ask again for ever. */
    static final int MOST_PER_DAY_TO_ONE = 5;
    /** The longest list anyone gets. */
    private static final int MOST_LISTED = 50;

    private final PaymentRequestRepository requests;
    private final HeldTransferService payments;
    private final HeldTransferRepository heldTransfers;
    private final TransferRepository transfers;
    private final WalletRepository wallets;
    private final Notices notices;
    private final NotificationService notifications;

    PaymentRequestService(PaymentRequestRepository requests, HeldTransferService payments,
            HeldTransferRepository heldTransfers, TransferRepository transfers, WalletRepository wallets, Notices notices,
            NotificationService notifications) {
        this.requests = requests;
        this.payments = payments;
        this.heldTransfers = heldTransfers;
        this.transfers = transfers;
        this.wallets = wallets;
        this.notices = notices;
        this.notifications = notifications;
    }

    /** The same request again is the one that is already open, because the answer to the first may have been lost. */
    @Transactional
    public PaymentRequestResponse ask(long requesterId, long payerId, long amount, String note) {
        if (requesterId == payerId) {
            throw ApiException.unprocessable("SAME_WALLET", "You can't ask yourself for money.");
        }
        // Of two requests at once, the second waits here and then sees the first.
        if (!wallets.findByIdForUpdate(requesterId).orElseThrow().isActive()) {
            throw ApiException.unprocessable("WALLET_FROZEN", "Your wallet is frozen, so you can't ask for money.");
        }
        List<PaymentRequest> open = requests.findOpen(requesterId, payerId, openedAfter());
        for (PaymentRequest same : open) {
            if (same.getAmount() == amount && Objects.equals(same.getNote(), note)) {
                return shownToRequester(same);
            }
        }
        if (open.size() >= MOST_OPEN_TO_ONE) {
            throw ApiException.unprocessable("TOO_MANY_OPEN", "You already ask " + wallets.findEmailById(payerId)
                    + " for money " + MOST_OPEN_TO_ONE + " times. Wait until they pay, or take one back.");
        }
        if (requests.countAsked(requesterId, payerId, Instant.now().minus(Duration.ofDays(1))) >= MOST_PER_DAY_TO_ONE) {
            throw ApiException.unprocessable("TOO_MANY_OPEN", "You already asked " + wallets.findEmailById(payerId)
                    + " for money " + MOST_PER_DAY_TO_ONE + " times today. Try again tomorrow.");
        }
        requireNotTooMany(requesterId);
        PaymentRequest request = requests.save(new PaymentRequest(requesterId, payerId, amount, note));
        // Without the note: it's a stranger's text, and this email comes from us.
        notices.add(wallets.findEmailById(payerId), Words.of("Someone asks you for money", "هناك من يطلب منك مالًا"), Words.of("""
                %s asks you for %s on Qirsh.

                To pay or decline, log in and open Requests. Only pay people you know.
                """, """
                يطلب منك %s مبلغ %s على قرش.

                للدفع أو الرفض، سجّل الدخول وافتح «الطلبات». لا تدفع إلا لمن تعرفه.
                """).with(wallets.findEmailById(requesterId), Words.pounds(amount)));
        notifications.add(payerId, NotificationKind.REQUESTED, requesterId, amount);
        return shownToRequester(request);
    }

    /**
     * Asks each of them for an equal share of a bill, or none of them if one can't be asked. The person who splits it pays a
     * share too, and what is left over: piasters that can't be shared equally, so nobody else pays more than anyone.
     */
    @Transactional
    public Split split(long requesterId, Set<Long> payerIds, long total, String note) {
        long share = total / (payerIds.size() + 1);
        if (share == 0) {
            throw ApiException.unprocessable("AMOUNT_TOO_SMALL", "This is too little to split between so many people.");
        }
        List<PaymentRequestResponse> asked = payerIds.stream().map(payer -> ask(requesterId, payer, share, note)).toList();
        return new Split(total - share * asked.size(), asked);
    }

    /** What the person who splits a bill pays, and what the others were asked for. */
    public record Split(long yourShare, List<PaymentRequestResponse> asked) {
    }

    /**
     * Needs no key: a request can only be paid once, so trying again gives what became of the first try. The request is
     * locked before any wallet, here and in a release, so this can't cause a deadlock.
     */
    @Transactional
    public Sent pay(long requestId, long payerId) {
        PaymentRequest request = lock(requestId);
        if (request.getPayerWalletId() != payerId) {
            throw notFound();
        }
        if (request.getStatus() == RequestStatus.PAID) {
            return new Sent(transfers.findById(request.getTransferId()).orElseThrow(), null);
        }
        HeldTransfer waiting = waitingFor(request);
        if (waiting != null) {
            return new Sent(null, waiting);
        }
        requireOpen(request);
        Sent sent = payments.send(payerId, request.getRequesterWalletId(), request.getAmount(), UUID.randomUUID(),
                request.getNote());
        if (sent.transfer() != null) {
            request.paidWith(sent.transfer());
        } else {
            request.waitsFor(sent.held());
        }
        return sent;
    }

    /** For the payer. Moves nothing, so it works while the wallet is frozen. */
    @Transactional
    public PaymentRequestResponse decline(long requestId, long payerId) {
        PaymentRequest request = lock(requestId);
        if (request.getPayerWalletId() != payerId) {
            throw notFound();
        }
        if (end(request, RequestStatus.DECLINED)) {
            notifications.add(request.getRequesterWalletId(), NotificationKind.REQUEST_DECLINED, payerId, request.getAmount());
        }
        return shown(request, request.getRequesterWalletId());
    }

    /** For the person who asked. */
    @Transactional
    public PaymentRequestResponse cancel(long requestId, long requesterId) {
        PaymentRequest request = lock(requestId);
        if (request.getRequesterWalletId() != requesterId) {
            throw notFound();
        }
        end(request, RequestStatus.CANCELLED);
        return shownToRequester(request);
    }

    @Transactional(readOnly = true)
    public List<PaymentRequestResponse> toPay(long walletId) {
        return shown(requests.findToPay(walletId, openedAfter(), endedAfter(), Limit.of(MOST_LISTED)));
    }

    @Transactional(readOnly = true)
    public List<PaymentRequestResponse> asked(long walletId) {
        return shown(requests.findAsked(walletId, openedAfter(), endedAfter(), Limit.of(MOST_LISTED)));
    }

    /** Ending it twice in the same way is fine: the answer to the first may have been lost. False if it had already ended so. */
    private boolean end(PaymentRequest request, RequestStatus how) {
        if (request.getStatus() == how) {
            return false;
        }
        if (waitingFor(request) != null) {
            throw ApiException.conflict("BEING_CHECKED", "This request was paid, and the payment waits for a check.");
        }
        requireOpen(request);
        request.end(how);
        return true;
    }

    private static void requireOpen(PaymentRequest request) {
        String how = switch (request.getStatus()) {
            case PAID -> "It was already paid.";
            case DECLINED -> "It was declined.";
            case CANCELLED -> "It was cancelled.";
            case PENDING -> request.getCreatedAt().isBefore(openedAfter()) ? "It's more than 30 days old." : null;
        };
        if (how != null) {
            throw ApiException.conflict("REQUEST_ENDED", "This request has ended. " + how);
        }
    }

    /** The payment for it that waits for a check now, or null. */
    private HeldTransfer waitingFor(PaymentRequest request) {
        if (request.getStatus() != RequestStatus.PENDING || request.getHeldTransferId() == null) {
            return null;
        }
        return heldTransfers.findById(request.getHeldTransferId()).filter(h -> h.getStatus() == HeldStatus.HELD).orElse(null);
    }

    private void requireNotTooMany(long requesterId) {
        // The one that has to be older than a day before there is room for one more.
        var times = requests.findTimesAsked(requesterId, PageRequest.of(MOST_PER_DAY - 1, 1));
        Duration wait = times.isEmpty() ? Duration.ZERO
                : Duration.between(Instant.now().minus(Duration.ofDays(1)), times.getFirst());
        if (wait.isPositive()) {
            throw ApiException.tooManyRequests("TOO_MANY_REQUESTS", "You can ask for money " + MOST_PER_DAY
                    + " times in 24 hours, and this would be more. Try again in " + WaitTime.inWords(wait) + ".",
                    WaitTime.seconds(wait));
        }
    }

    private PaymentRequest lock(long requestId) {
        return requests.findByIdForUpdate(requestId).orElseThrow(PaymentRequestService::notFound);
    }

    private PaymentRequestResponse shownToRequester(PaymentRequest request) {
        return shown(request, request.getPayerWalletId());
    }

    private PaymentRequestResponse shown(PaymentRequest request, long otherWalletId) {
        return PaymentRequestResponse.of(request, waitingFor(request) == null ? null : HeldStatus.HELD,
                wallets.findEmailById(otherWalletId), openedAfter());
    }

    private static List<PaymentRequestResponse> shown(List<Row> rows) {
        return rows.stream().map(row -> PaymentRequestResponse.of(row.request(), row.held(), row.counterparty(),
                openedAfter())).toList();
    }

    private static Instant openedAfter() {
        return Instant.now().minus(OPEN_FOR);
    }

    private static Instant endedAfter() {
        return Instant.now().minus(ENDED_SHOWS_FOR);
    }

    /** Someone else's request looks like none, so nobody can find out which numbers exist. */
    private static ApiException notFound() {
        return ApiException.notFound("REQUEST_NOT_FOUND", "This request doesn't exist.");
    }
}
