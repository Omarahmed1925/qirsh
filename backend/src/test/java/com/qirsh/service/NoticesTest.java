package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ServerSocket;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import com.qirsh.IntegrationTest;
import com.qirsh.TestMailSender;

/** Emails that are saved with what they are about, and sent later. */
@IntegrationTest
class NoticesTest {

    @Autowired Notices notices;
    @Autowired JdbcTemplate db;
    @Autowired TestMailSender mail;
    @Autowired TransactionTemplate transaction;

    private final String email = UUID.randomUUID() + "@test.example";

    @BeforeEach
    void onlyOurs() {
        db.update("delete from notices");
    }

    @AfterEach
    void mailWorksAgain() {
        mail.keepEmails();
    }

    @Test
    void sendsEachOneOnce() {
        add("First");
        add("Second");
        notices.sendWaiting();
        notices.sendWaiting();
        assertThat(mail.sentTo(email)).extracting(e -> e.subject()).containsExactly("First", "Second");
        assertThat(waiting()).isZero();
    }

    @Test
    void whatIsRolledBackIsNeverSent() {
        transaction.executeWithoutResult(tx -> {
            notices.add(email, "Never", "x");
            tx.setRollbackOnly();
        });
        notices.sendWaiting();
        assertThat(mail.sentTo(email)).isEmpty();
        assertThatThrownBy(() -> notices.add(email, "Alone", "x")).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aBrokenMailServerOnlyMakesItLate(CapturedOutput output) throws Exception {
        add("Late");
        add("Later");
        breakMail();
        notices.sendWaiting();
        assertThat(db.queryForList("select attempts from notices order by id", Integer.class))
                .as("stops at the first failure").containsExactly(1, 0);
        assertThat(output.getAll()).contains("wasn't sent").doesNotContain(email);

        mail.keepEmails();
        notices.sendWaiting();
        assertThat(mail.sentTo(email)).extracting(e -> e.subject()).containsExactly("Later");
        db.update("update notices set next_try_at = now()");
        notices.sendWaiting();
        assertThat(mail.sentTo(email)).extracting(e -> e.subject()).containsExactly("Later", "Late");
    }

    @Test
    void givesUpInTheEnd() throws Exception {
        add("Hopeless");
        breakMail();
        db.update("update notices set attempts = ?", Notices.MOST_TRIES - 2);
        notices.sendWaiting();
        assertThat(waiting()).isOne();
        assertThat(db.queryForObject("select next_try_at <= now() + interval '4 hours' from notices", Boolean.class)).isTrue();
        db.update("update notices set next_try_at = now()");
        notices.sendWaiting();
        assertThat(waiting()).isZero();
    }

    private void add(String subject) {
        transaction.executeWithoutResult(tx -> notices.add(email, subject, "What happened"));
    }

    private void breakMail() throws Exception {
        try (var socket = new ServerSocket(0)) {
            mail.sendThrough("127.0.0.1", socket.getLocalPort());
        }
    }

    private long waiting() {
        return db.queryForObject("select count(*) from notices", Long.class);
    }
}
