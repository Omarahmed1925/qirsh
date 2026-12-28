package com.qirsh.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.qirsh.dto.ScheduledPaymentResponse;
import com.qirsh.exception.ApiException;
import com.qirsh.model.NotificationKind;
import com.qirsh.model.Repeats;
import com.qirsh.model.ScheduledPayment;
import com.qirsh.repository.ScheduledPaymentRepository;
import com.qirsh.repository.WalletRepository;
import com.qirsh.service.HeldTransferService.Sent;
import com.qirsh.util.Words;

/** Payments planned ahead. On its day, each is a normal payment, with the same limits and checks as any other. */
@Service
public class ScheduledPaymentService {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    /** They are paid from this hour, so nobody's money moves while they sleep. */
    private static final int PAID_FROM_HOUR = 8;
    static final int MOST_PLANNED = 20;
    private static final int BATCH = 100;

    private static final Logger log = LoggerFactory.getLogger(ScheduledPaymentService.class);

    private final ScheduledPaymentRepository planned;
    private final HeldTransferService payments;
    private final WalletRepository wallets;
    private final Notices notices;
    private final TransactionTemplate transaction;
    private final NotificationService notifications;

    ScheduledPaymentService(ScheduledPaymentRepository planned, HeldTransferService payments, WalletRepository wallets,
            Notices notices, TransactionTemplate transaction, NotificationService notifications) {
        this.planned = planned;
        this.payments = payments;
        this.wallets = wallets;
        this.notices = notices;
        this.transaction = transaction;
        this.notifications = notifications;
    }

    /** The same plan again is the one there is, because the answer to the first may have been lost. */
    @Transactional
    public ScheduledPaymentResponse plan(long fromId, long toId, long amount, String note, Repeats repeats, LocalDate firstOn) {
        if (fromId == toId) {
            throw ApiException.unprocessable("SAME_WALLET", "You can't plan a payment to yourself.");
        }
        LocalDate today = LocalDate.now(CAIRO);
        if (!firstOn.isAfter(today) || firstOn.isAfter(today.plusYears(1))) {
            throw ApiException.unprocessable("DAY_NOT_POSSIBLE", "Choose a day from tomorrow to a year from now.");
        }
        // Of two plans at once, the second waits here and then sees the first.
        if (!wallets.findByIdForUpdate(fromId).orElseThrow().isActive()) {
            throw ApiException.unprocessable("WALLET_FROZEN", "Your wallet is frozen, so you can't plan payments.");
        }
        List<ScheduledPayment> all = planned.findPlanned(fromId);
        for (ScheduledPayment same : all) {
            if (same.getToWalletId() == toId && same.getAmount() == amount && same.getRepeats() == repeats
                    && same.getNextOn().equals(firstOn) && Objects.equals(same.getNote(), note)) {
                return shown(same);
            }
        }
        if (all.size() >= MOST_PLANNED) {
            throw ApiException.unprocessable("TOO_MANY_PLANNED", "You already have " + MOST_PLANNED
                    + " planned payments, which is the most. Stop one first.");
        }
        // Each one sends an email.
        if (planned.countByFromWalletIdAndCreatedAtAfter(fromId, Instant.now().minus(Duration.ofDays(1))) >= MOST_PLANNED) {
            throw ApiException.unprocessable("TOO_MANY_PLANNED", "You planned " + MOST_PLANNED
                    + " payments in 24 hours, which is the most. Try again tomorrow.");
        }
        ScheduledPayment payment = planned.save(new ScheduledPayment(fromId, toId, amount, note, repeats, firstOn));
        // It moves money later without a login, so the owner must hear of one that someone else planned.
        notices.add(wallets.findEmailById(fromId), Words.of("You planned a payment", "خططت لدفعة"), Words.of("""
                You planned to send %s to %s. The first day is %s.

                If this wasn't you, choose "Forgot your password?" on Qirsh. A new password also stops every planned payment.
                """, """
                خططت لإرسال %s إلى %s. أول موعد هو %s.

                إذا لم يكن هذا أنت، فاختر «نسيت كلمة المرور؟» في قرش. كلمة المرور الجديدة توقف أيضًا كل الدفعات المخططة.
                """).with(Words.pounds(amount), wallets.findEmailById(toId), Words.day(firstOn)));
        return shown(payment);
    }

    /** Joins the transaction that sets a new password: whoever knew the old one may have planned them. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void stopAllOf(long userId, String email) {
        int stopped = planned.stopAllOf(userId);
        if (stopped > 0) {
            notices.add(email, Words.of("Your planned payments were stopped", "تم إيقاف دفعاتك المخططة"), Words.of("""
                    You chose a new password, so we stopped what was planned with the old one: %s.

                    If you still want them, log in and plan them again.
                    """, """
                    اخترت كلمة مرور جديدة، فأوقفنا ما خُطط له بالقديمة. عدد الدفعات: %s.

                    إذا كنت ما زلت تريدها، فسجّل الدخول وخطط لها من جديد.
                    """).with(Words.of(stopped == 1 ? "1 payment" : stopped + " payments", String.valueOf(stopped))));
        }
    }

    @Transactional(readOnly = true)
    public List<ScheduledPaymentResponse> list(long walletId) {
        return planned.findForSender(walletId);
    }

    /** Stopping twice is fine. Moves nothing, so it works while the wallet is frozen. */
    @Transactional
    public void stop(long id, long walletId) {
        // Someone else's looks like none, so nobody can find out which numbers exist.
        planned.findByIdForUpdate(id).filter(p -> p.getFromWalletId() == walletId).orElseThrow(() ->
                ApiException.notFound("SCHEDULED_PAYMENT_NOT_FOUND", "This planned payment doesn't exist.")).stop();
    }

    @Scheduled(fixedDelayString = "${app.scheduled-payments.pay-every}")
    public void payDue() {
        LocalDate today = ZonedDateTime.now(CAIRO).minusHours(PAID_FROM_HOUR).toLocalDate();
        long last = 0;
        List<Long> due;
        do {
            due = planned.findDue(today, last, Limit.of(BATCH));
            for (long id : due) {
                last = id;
                try {
                    pay(id, today);
                } catch (RuntimeException e) {
                    // One that fails must not keep the others from being paid. It is still due, so the next run tries again.
                    log.error("Planned payment {} failed", id, e);
                }
            }
        } while (due.size() == BATCH);
    }

    /**
     * The money moves and the next day is set in one transaction. So it can't be paid twice, also not when the API stops in
     * between or runs more than once.
     */
    private void pay(long id, LocalDate today) {
        try {
            transaction.executeWithoutResult(status -> {
                ScheduledPayment payment = planned.findByIdForUpdate(id).orElseThrow();
                if (!payment.isDue(today)) {
                    return; // stopped, or another copy of the API paid it
                }
                if (!wallets.isOwnerActive(payment.getFromWalletId())) {
                    throw ApiException.unprocessable("ACCOUNT_SUSPENDED", "Your account is suspended.");
                }
                Sent sent = payments.send(payment.getFromWalletId(), payment.getToWalletId(), payment.getAmount(),
                        UUID.randomUUID(), payment.getNote());
                payment.moveOn(today);
                if (sent.transfer() != null) {
                    tell(payment, Words.of("Your planned payment was sent", "تم إرسال دفعتك المخططة"),
                            Words.of("We sent %s, as you planned.", "أرسلنا %s كما خططت."));
                } else {
                    tell(payment, Words.of("Your planned payment waits for a check", "دفعتك المخططة تنتظر المراجعة"), Words.of(
                            "%s, which you planned, is unusual for you, so someone checks it first. It hasn't left your wallet.",
                            "خططت لإرسال %s، وهذا غير معتاد منك، لذلك نراجعه أولًا. لم يخرج المبلغ من محفظتك."));
                }
                notifyOwner(payment, sent.transfer() != null ? NotificationKind.PLANNED_SENT : NotificationKind.PLANNED_HELD);
            });
        } catch (ApiException refusal) {
            if (refusal.getStatus() == HttpStatus.TOO_MANY_REQUESTS) {
                return; // too many payments today, so it goes out once there is room again
            }
            transaction.executeWithoutResult(status -> {
                ScheduledPayment payment = planned.findByIdForUpdate(id).orElseThrow();
                if (!payment.isDue(today)) {
                    return;
                }
                payment.missed();
                payment.moveOn(today);
                Words why = Words.of(refusal.getMessage(), inArabic(refusal));
                tell(payment, Words.of("Your planned payment wasn't sent", "لم تُرسل دفعتك المخططة"), Words.of(
                        "We couldn't send %s, which you planned. " + why.english().replace("%", "%%")
                                + "\n\nNo money moved. You can still send it yourself.",
                        "لم نتمكن من إرسال %s كما خططت. " + why.arabic() + "\n\nلم يتحرك أي مبلغ. ما زال بإمكانك إرساله بنفسك."));
                notifyOwner(payment, NotificationKind.PLANNED_MISSED);
            });
        }
    }

    private void notifyOwner(ScheduledPayment payment, NotificationKind kind) {
        notifications.add(payment.getFromWalletId(), kind, payment.getToWalletId(), payment.getAmount());
    }

    private static String inArabic(ApiException refusal) {
        return switch (refusal.getCode()) {
            case "INSUFFICIENT_BALANCE" -> "رصيدك لا يكفي.";
            case "WALLET_FROZEN" -> "محفظتك مجمدة.";
            case "ACCOUNT_SUSPENDED" -> "حسابك موقوف.";
            case "RECIPIENT_UNAVAILABLE" -> "لا يمكن لهذه المحفظة استلام المال الآن.";
            case "TOO_MANY_WAITING" -> "لديك دفعات كثيرة تنتظر المراجعة.";
            default -> "سجّل الدخول لمعرفة المزيد.";
        };
    }

    /** {@code what} has a place for the amount and who gets it. Without the note, as in every email: it could hold anything. */
    private void tell(ScheduledPayment payment, Words subject, Words what) {
        Words payee = Words.of("%s to %s", "%s إلى %s")
                .with(Words.pounds(payment.getAmount()), wallets.findEmailById(payment.getToWalletId()));
        Words next = payment.getNextOn() == null ? Words.of("", "") : Words.of("""


                The next one is on %s. To stop it, log in and look under Planned payments.""", """


                موعد الدفعة التالية %s. لإيقافها، سجّل الدخول وابحث تحت «دفعات مخططة».""").with(Words.day(payment.getNextOn()));
        notices.add(wallets.findEmailById(payment.getFromWalletId()), subject, Words.of("%s%s\n", "%s%s\n").with(what.with(payee), next));
    }

    private ScheduledPaymentResponse shown(ScheduledPayment p) {
        return new ScheduledPaymentResponse(p.getId(), wallets.findEmailById(p.getToWalletId()), p.getAmount(), p.getNote(),
                p.getRepeats(), p.getNextOn(), p.getLastMissedOn());
    }
}
