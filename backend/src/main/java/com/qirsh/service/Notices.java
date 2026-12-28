package com.qirsh.service;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.model.Language;
import com.qirsh.util.Words;

/**
 * Emails that tell someone what happened. One is saved in the transaction that it is about, and sent a moment later. So
 * nobody hears of something that was rolled back, and a mail server that is down only makes it late.
 */
@Component
public class Notices {

    /** The wait doubles after each try, up to 4 hours, so the last one is more than a day after the first. */
    static final int MOST_TRIES = 14;
    /** After this many, other scheduled work gets its turn. */
    private static final int MOST_PER_RUN = 100;

    private static final Logger log = LoggerFactory.getLogger(Notices.class);

    private record Notice(long id, String email, String subject, String text, int attempts) {
    }

    private final JdbcClient db;
    private final Mailer mailer;

    Notices(JdbcClient db, Mailer mailer) {
        this.db = db;
        this.mailer = mailer;
    }

    /** Joins the transaction of what it is about, and refuses to run without one. */
    @Transactional(propagation = Propagation.MANDATORY)
    void add(String email, String subject, String text) {
        db.sql("insert into notices (email, subject, text) values (?, ?, ?)").params(email, subject, text).update();
    }

    /** In the language that this person uses. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String email, Words subject, Words text) {
        Language language = db.sql("select language from users where email = ?").param(email).query(Language.class)
                .optional().orElse(Language.EN);
        add(email, subject.in(language), text.in(language));
    }

    /** Stops at the first failure: the mail server is probably down. The others are tried in the next run. */
    @Scheduled(fixedDelayString = "${app.notices.send-every}")
    void sendWaiting() {
        boolean sent = true;
        for (int i = 0; sent && i < MOST_PER_RUN; i++) {
            sent = takeNext().map(this::send).orElse(false);
        }
    }

    /**
     * Counts the try before it is made, in a transaction of its own. So no other copy of the API sends the same one, and
     * no database connection waits for the mail server. If the API stops in between, it is tried again later.
     */
    private Optional<Notice> takeNext() {
        return db.sql("""
                update notices set attempts = attempts + 1,
                    next_try_at = now() + least(interval '4 hours', interval '1 minute' * power(2, attempts))
                where id = (select id from notices where next_try_at <= now()
                            order by next_try_at, id limit 1 for update skip locked)
                returning id, email, subject, text, attempts
                """).query(Notice.class).optional();
    }

    private boolean send(Notice notice) {
        try {
            mailer.sendNotice(notice.email(), notice.subject(), notice.text());
        } catch (MailException e) {
            boolean last = notice.attempts() >= MOST_TRIES;
            log.warn("Notice {} wasn't sent. {} {}", notice.id(), last ? "That was the last try." : "It is tried again later.",
                    Mailer.describe(e));
            if (last) {
                delete(notice);
            }
            return false;
        }
        delete(notice);
        return true;
    }

    private void delete(Notice notice) {
        db.sql("delete from notices where id = ?").param(notice.id()).update();
    }
}
