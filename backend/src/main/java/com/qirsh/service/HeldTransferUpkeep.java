package com.qirsh.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.repository.UserRepository;
import com.qirsh.util.Words;

/** Sees to it that a held payment doesn't wait forever: admins hear about it, and after a week it ends. */
@Component
public class HeldTransferUpkeep {

    private static final Logger log = LoggerFactory.getLogger(HeldTransferUpkeep.class);

    private final JdbcClient db;
    private final Notices notices;
    private final Mailer mailer;
    private final UserRepository users;

    HeldTransferUpkeep(JdbcClient db, Notices notices, Mailer mailer, UserRepository users) {
        this.db = db;
        this.notices = notices;
        this.mailer = mailer;
        this.users = users;
    }

    /**
     * Ends the payments that nobody decided about in 7 days, and tells the senders. One statement: a row that an admin is
     * deciding about is locked, and once that ends, the row no longer matches.
     */
    @Scheduled(cron = "0 7 * * * *")
    @Transactional
    public void expireOld() {
        int expired = db.sql("""
                with expired as (
                    update held_transfers set status = 'EXPIRED', decided_at = now()
                    where status = 'HELD' and created_at < now() - interval '7 days'
                    returning from_wallet_id, to_wallet_id, amount)
                insert into notifications (wallet_id, kind, other_wallet_id, amount)
                select from_wallet_id, 'HELD_EXPIRED', to_wallet_id, amount from expired
                """).update();
        if (expired > 0) {
            log.info("Held payments that expired: {}", expired);
        }
    }

    /** One email for all payments that no admin has heard of, at most once an hour. It names no person and no amount. */
    @Scheduled(fixedDelayString = "${app.review.tell-admins-every}")
    @Transactional
    public void tellAdmins() {
        var admins = users.findWorkingAdmins();
        if (admins.isEmpty()) {
            return;
        }
        int news = db.sql("""
                update held_transfers set admins_told_at = now()
                where status = 'HELD' and admins_told_at is null
                    and not exists (select 1 from held_transfers where admins_told_at > now() - interval '1 hour')
                """).update();
        if (news == 0) {
            return;
        }
        for (String admin : admins) {
            notices.add(admin, news == 1
                    ? Words.of("A payment is waiting for a check", "دفعة تنتظر المراجعة")
                    : Words.of("%s payments are waiting for a check", "دفعات تنتظر المراجعة: %s").with(news), Words.of("""
                    Someone is waiting for a decision in Qirsh. Log in to release or decline it:

                    %s/#admin

                    A payment that nobody decides about ends after 7 days, and isn't sent.
                    """, """
                    هناك من ينتظر قرارًا في قرش. سجّل الدخول للموافقة على الدفعة أو رفضها:

                    %s/#admin

                    الدفعة التي لا يقرر أحد بشأنها تنتهي بعد 7 أيام ولا تُرسل.
                    """).with(mailer.appUrl()));
        }
    }
}
