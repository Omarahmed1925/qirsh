package com.qirsh.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.qirsh.service.BooksCheck.Difference;
import com.qirsh.service.BooksCheck.Result;

/**
 * Checks the books every night and tells the operator: always in the log, and by email if there is an address for
 * it. It never repairs anything, because a person has to find the cause first.
 */
@Component
public class NightlyBooksCheck {

    private static final Logger log = LoggerFactory.getLogger(NightlyBooksCheck.class);

    private final BooksCheck check;
    private final MailSender mail;
    private final String from;
    private final String alertEmail;

    NightlyBooksCheck(BooksCheck check, MailSender mail, @Value("${app.mail.from}") String from,
            @Value("${app.books-check.alert-email}") String alertEmail) {
        this.check = check;
        this.mail = mail;
        this.from = from;
        this.alertEmail = alertEmail;
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "Africa/Cairo")
    void run() {
        Result result;
        try {
            result = check.run();
        } catch (RuntimeException e) {
            log.error("The books were not checked", e);
            alert("Qirsh: the books weren't checked", """
                    The nightly check of the books couldn't run, so nobody knows if they match.

                    The reason is in the API's log, after "The books were not checked". The next check is tomorrow night.
                    """);
            return;
        }
        if (result.matches()) {
            log.info("The books match. Wallets checked: {}", result.wallets());
            return;
        }
        String summary = ("The books don't match. Wallets that differ from the ledger: %d of %d. Sum of all balances, "
                + "which must be 0: %d piasters.").formatted(result.differing(), result.wallets(), result.sum());
        log.error("{} At most {} wallets are listed.", summary, BooksCheck.MAX_LISTED);
        for (Difference d : result.listed()) {
            log.error("Wallet {}: stored balance {}, ledger balance {}, difference {} (piasters)", d.walletId(),
                    d.stored(), d.ledger(), d.difference());
        }
        alert("Qirsh: the books don't match", summary + """


                The wallets are in the API's log, after "The books don't match". Nothing was changed. Find the cause
                before you correct a balance.
                """);
    }

    private void alert(String subject, String text) {
        if (alertEmail.isBlank()) {
            return;
        }
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(alertEmail);
        message.setSubject(subject);
        message.setText(text);
        try {
            mail.send(message);
        } catch (MailException e) {
            log.error("The alert email wasn't sent: {}", kind(e));
        }
    }

    /** Only the kinds of error. Their messages aren't logged, because mail servers repeat the address in them. */
    private static String kind(MailException e) {
        Throwable cause = e instanceof MailSendException failed && failed.getMessageExceptions().length > 0
                ? failed.getMessageExceptions()[0] : e;
        return e.getClass().getSimpleName() + ", "
                + NestedExceptionUtils.getMostSpecificCause(cause).getClass().getSimpleName();
    }
}
