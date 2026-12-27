package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.MailSender;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.SimpleTriggerContext;

import com.qirsh.PlainMailServer;
import com.qirsh.TestMailSender;
import com.qirsh.TestMailSender.Email;

@ExtendWith(OutputCaptureExtension.class)
class NightlyBooksCheckTest extends BooksTestSupport {

    private static final String FROM = "Qirsh <no-reply@test.example>";

    @Autowired NightlyBooksCheck nightly;
    @Autowired TestMailSender mail;
    @Autowired List<ScheduledTaskHolder> scheduled;

    private final String operator = newEmail();

    @AfterEach
    void keepEmails() {
        mail.keepEmails();
    }

    @Test
    void isScheduledOnceForThreeInTheMorningInCairo() {
        List<CronTask> tasks = scheduled.stream().flatMap(holder -> holder.getScheduledTasks().stream())
                .map(ScheduledTask::getTask).filter(task -> task.toString().contains("NightlyBooksCheck"))
                .map(CronTask.class::cast).toList();

        assertThat(tasks).hasSize(1);
        // 03:00 in Cairo is 01:00 UTC in winter and 00:00 UTC in summer.
        assertThat(nextRun(tasks.getFirst(), "2027-01-10T12:00:00Z")).isEqualTo("2027-01-11T01:00:00Z");
        assertThat(nextRun(tasks.getFirst(), "2027-01-11T01:00:00Z")).isEqualTo("2027-01-12T01:00:00Z");
        assertThat(nextRun(tasks.getFirst(), "2027-07-10T12:00:00Z")).isEqualTo("2027-07-11T00:00:00Z");
    }

    private static Instant nextRun(CronTask task, String after) {
        Instant last = Instant.parse(after);
        return task.getTrigger().nextExecution(new SimpleTriggerContext(last, last, last));
    }

    @Test
    void saysTheBooksMatchAndEmailsNobody(CapturedOutput output) {
        send(walletWith(1_000), walletWith(500), 300);
        int emails = mail.count();

        alerting(operator).run();

        assertThat(lines(output, "INFO")).singleElement().asString()
                .endsWith("The books match. Wallets checked: " + db.queryForObject("select count(*) from wallets", Long.class));
        assertThat(lines(output, "ERROR")).isEmpty();
        assertThat(mail.count()).isEqualTo(emails);
    }

    @Test
    void logsTheDifferenceAndSendsOneEmail(CapturedOutput output) {
        String customer = newEmail();
        long alice = walletOf(customer, 1_000);
        int emails = mail.count();

        whileOffBy(-25, alice, () -> alerting(operator).run());

        long wallets = db.queryForObject("select count(*) from wallets", Long.class);
        String summary = "The books don't match. Wallets that differ from the ledger: 1 of " + wallets
                + ". Sum of all balances, which must be 0: -25 piasters.";
        assertThat(lines(output, "ERROR")).satisfiesExactly(
                line -> assertThat(line).contains(summary),
                line -> assertThat(line).endsWith("Wallet " + alice
                        + ": stored balance 975, ledger balance 1000, difference -25 (piasters)"));
        assertThat(lines(output, "INFO")).isEmpty();

        assertThat(mail.count()).isEqualTo(emails + 1);
        Email email = mail.sentTo(operator).getFirst();
        assertThat(email.subject()).isEqualTo("Qirsh: the books don't match");
        assertThat(email.text()).contains(summary).contains("log");

        assertThat(output.getAll() + email.subject() + email.text()).doesNotContain(customer);
    }

    /** The application's own bean, with the default settings. */
    @Test
    void withoutAnAlertAddressItOnlyLogs(CapturedOutput output) {
        long alice = walletWith(1_000);
        int emails = mail.count();

        whileOffBy(25, alice, nightly::run);

        assertThat(lines(output, "ERROR")).hasSize(2);
        assertThat(mail.count()).isEqualTo(emails);
    }

    @Test
    void listsAHundredWalletsAndCountsThemAll(CapturedOutput output) {
        List<Long> many = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            many.add(walletWith(0));
        }

        whileOffBy(1, many, () -> alerting("").run());

        assertThat(lines(output, "ERROR")).hasSize(101);
        assertThat(lines(output, "ERROR").getFirst()).contains("differ from the ledger: 101 of ");
        assertThat(lines(output, "ERROR").stream().filter(line -> line.contains(": stored balance"))).hasSize(100);
    }

    private void whileOffBy(long amount, List<Long> wallets, Runnable test) {
        if (wallets.isEmpty()) {
            test.run();
        } else {
            whileOffBy(amount, wallets.getFirst(), () -> whileOffBy(amount, wallets.subList(1, wallets.size()), test));
        }
    }

    /** Like real ones, this mail server repeats the address when it refuses it. */
    @Test
    @Timeout(30)
    void aRefusedAlertIsLoggedWithoutItsAddress(CapturedOutput output) throws Exception {
        long alice = walletWith(1_000);
        try (var server = new PlainMailServer(PlainMailServer.Refuses.RECIPIENT)) {
            mail.sendUnencryptedThrough(server.port());

            whileOffBy(25, alice, () -> assertThatCode(alerting(operator)::run).doesNotThrowAnyException());

            assertThat(server.received()).anyMatch(line -> line.contains(operator));
        }
        assertAlertNotSent(output, operator);
        assertThat(lines(output, "ERROR").getLast()).contains("SMTPAddressFailedException");
    }

    @Test
    @Timeout(30)
    void anUnreachableMailServerDoesntHideTheDifference(CapturedOutput output) throws Exception {
        long alice = walletWith(1_000);
        mail.sendThrough("127.0.0.1", closedPort());
        whileOffBy(25, alice, () -> assertThatCode(alerting(operator)::run).doesNotThrowAnyException());
        assertAlertNotSent(output, operator);
    }

    @Test
    void anAlertAddressThatIsntOneIsLoggedWithoutIt(CapturedOutput output) {
        long alice = walletWith(1_000);
        String two = operator + ", " + newEmail();
        whileOffBy(25, alice, () -> assertThatCode(alerting(two)::run).doesNotThrowAnyException());
        assertAlertNotSent(output, operator);
    }

    private static void assertAlertNotSent(CapturedOutput output, String address) {
        assertThat(lines(output, "ERROR")).hasSize(3);
        assertThat(lines(output, "ERROR").get(1)).contains("difference 25");
        assertThat(lines(output, "ERROR").getLast()).contains("The alert email wasn't sent: Mail");
        assertThat(output.getAll()).doesNotContain(address);
    }

    /** Starts only the check, with the real application.yml and a database that can't be reached. */
    @Test
    void saysSoWhenTheBooksCouldntBeChecked(CapturedOutput output) throws Exception {
        var noDatabase = new BooksCheck(JdbcClient.create(
                new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + closedPort() + "/qirsh", "qirsh", "qirsh")));
        var app = new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(BooksCheck.class, () -> noDatabase).withBean(MailSender.class, () -> mail)
                .withUserConfiguration(NightlyBooksCheck.class);
        int emails = mail.count();

        app.withPropertyValues("ALERT_EMAIL=" + operator).run(context ->
                assertThatCode(context.getBean(NightlyBooksCheck.class)::run).doesNotThrowAnyException());

        assertThat(lines(output, "ERROR")).singleElement().asString().contains("The books were not checked");
        assertThat(output.getAll()).contains("PSQLException").doesNotContain("The books match");
        assertThat(mail.count()).isEqualTo(emails + 1);
        assertThat(mail.sentTo(operator).getFirst().subject()).isEqualTo("Qirsh: the books weren't checked");

        app.run(context -> context.getBean(NightlyBooksCheck.class).run());

        assertThat(lines(output, "ERROR")).hasSize(2);
        assertThat(mail.count()).isEqualTo(emails + 1);
    }

    private NightlyBooksCheck alerting(String address) {
        return new NightlyBooksCheck(check, mail, FROM, address);
    }

    /** What the check itself wrote at this level. */
    private static List<String> lines(CapturedOutput output, String level) {
        return output.getAll().lines()
                .filter(line -> line.contains(" " + level + " ") && line.contains("NightlyBooksCheck")).toList();
    }

    private static int closedPort() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
