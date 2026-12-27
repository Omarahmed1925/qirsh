package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.zaxxer.hikari.HikariDataSource;

/** A month of someone's wallet as a file. Past months are written with SQL, because transfers are always made now. */
@IntegrationTest
class StatementTest extends ApiTestSupport {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");
    private static final String CSV_HEADER = "Date,Time,Description,Money in (EGP),Money out (EGP),Balance (EGP)\r\n";

    @Autowired DataSource dataSource;

    private final String alice = newEmail(), bob = newEmail();

    @AfterEach
    void booksBalance() {
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
        assertThat(db.queryForList("""
                select w.id from wallets w left join ledger_entries e on e.wallet_id = w.id
                group by w.id
                having w.balance <> coalesce(sum(case e.direction when 'CREDIT' then e.amount else -e.amount end), 0)
                """)).as("wallets whose balance doesn't match their ledger").isEmpty();
    }

    // ---------- which months ----------

    @Test
    void listsEveryMonthFromTheFirstEntryToNowNewestFirst() throws Exception {
        String login = register(alice);
        months(login).andExpect(status().isOk()).andExpect(jsonPath("$.months", hasSize(0)));

        addMoney(alice, 1_000, "2026-02-10T12:00");
        addMoney(alice, 1_000, "2026-05-10T12:00");

        List<String> expected = new ArrayList<>();
        for (YearMonth m = thisMonth(); !m.isBefore(YearMonth.of(2026, 2)); m = m.minusMonths(1)) {
            expected.add(m.toString());
        }
        String json = months(login).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<List<String>>read(json, "$.months")).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource({ "2026-01-31T22:30:00Z, 2026-02, 2026-01, 1 Feb 2026",     // winter: two hours ahead of UTC
            "2026-07-31T21:30:00Z, 2026-08, 2026-07, 1 Aug 2026" })        // summer: three
    void aMonthIsAMonthInCairo(Instant at, YearMonth month, YearMonth before, String date) throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-01-01T00:00");
        move(null, alice, 250, at);

        assertThat(csv(login, month)).isEqualTo(CSV_HEADER + month + "-01,00:30,Added money,2.50,,3.50\r\n");
        assertThat(csv(login, before)).doesNotContain("2.50");
        assertThat(pdf(login, month)).contains(squeezed(date + ", 00:30"));
        assertThat(pdf(login, before)).doesNotContain("2.50");
    }

    @ParameterizedTest
    @ValueSource(strings = { "2026-01", "0001-01", "9999-12", "next" })
    void thereIsNoStatementForAMonthThatIsntListed(String month) throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-02-10T12:00");
        String asked = month.equals("next") ? thisMonth().plusMonths(1).toString() : month;
        for (String format : List.of("pdf", "csv")) {
            download(login, asked, format).andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(header().doesNotExist("Content-Disposition"))
                    .andExpect(jsonPath("$.code").value("STATEMENT_NOT_FOUND"))
                    .andExpect(jsonPath("$.detail").value("There's no statement for this month."));
        }
    }

    @Test
    void thereIsNoStatementWhenNothingHasMoved() throws Exception {
        download(register(alice), thisMonth().toString(), "pdf").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("STATEMENT_NOT_FOUND"));
    }

    @ParameterizedTest
    @ValueSource(strings = { "2026-13?format=csv", "2026-1?format=csv", "december?format=pdf", "2026-02-01?format=pdf",
            "2026-02?format=xlsx", "2026-02?format=", "2026-02" })
    void refusesAMalformedMonthOrFormat(String path) throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-02-10T12:00");
        for (var accept : List.of(MediaType.ALL, MediaType.APPLICATION_PDF)) {
            mvc.perform(as(login, get("/statements/" + path)).accept(accept)).andExpect(status().isBadRequest())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("BAD_REQUEST"));
        }
    }

    // ---------- what is in the files ----------

    @Test
    void theCsvHasOneRowPerTransferOldestFirst() throws Exception {
        String login = register(alice);
        register(bob);
        addMoney(alice, 200_000, "2026-03-01T09:05");
        move(alice, bob, 125_075, "2026-03-05T14:30");
        move(bob, alice, 7, "2026-03-31T23:59");
        addMoney(alice, 999, "2026-04-01T00:00");

        download(login, "2026-03", "csv").andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"qirsh-statement-2026-03.csv\""));
        assertThat(csv(login, YearMonth.of(2026, 3))).isEqualTo(CSV_HEADER
                + "2026-03-01,09:05,Added money,2000.00,,2000.00\r\n"
                + "2026-03-05,14:30,To " + bob + ",,1250.75,749.25\r\n"
                + "2026-03-31,23:59,From " + bob + ",0.07,,749.32\r\n");
    }

    @Test
    void thePdfHasTheEmailThePeriodTheTotalsAndEveryTransfer() throws Exception {
        String login = register(alice);
        register(bob);
        addMoney(alice, 100_000, "2026-02-01T12:00");
        addMoney(alice, 200_000, "2026-03-01T09:05");
        move(alice, bob, 125_075, "2026-03-05T14:30");
        move(bob, alice, 7, "2026-03-31T23:59");

        download(login, "2026-03", "pdf").andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"qirsh-statement-2026-03.pdf\""));
        assertThat(pdf(login, YearMonth.of(2026, 3)))
                .contains(squeezed("Qirsh statement " + alice + " 1 to 31 March 2026 Opening balance 1,000.00 EGP "
                        + "Money in 2,000.07 EGP Money out 1,250.75 EGP Closing balance 1,749.32 EGP"))
                .contains(squeezed("Balance (EGP) 1 Mar 2026, 09:05 Added money 2,000.00 3,000.00 "
                        + "5 Mar 2026, 14:30 To " + bob + " 1,250.75 1,749.25 "
                        + "31 Mar 2026, 23:59 From " + bob + " 0.07 1,749.32"))
                .contains(squeezed("Times are Cairo time"), squeezed("Page 1 of 1"));
    }

    @Test
    void everyBalanceFollowsFromTheOneBefore() throws Exception {
        String login = register(alice);
        register(bob);
        addMoney(alice, 500_000, "2026-01-15T10:00");
        move(alice, bob, 123_456, "2026-01-20T10:00");
        // Nothing in February.
        move(bob, alice, 1, "2026-03-01T00:00");
        move(alice, bob, 300_000, "2026-03-31T23:59");
        topUp(login, 4_321).andExpect(status().isCreated());
        send(login, bob, "1111").andExpect(status().isCreated());

        long balance = 0;
        for (YearMonth m = YearMonth.of(2026, 1); !m.isAfter(thisMonth()); m = m.plusMonths(1)) {
            String text = pdf(login, m);
            assertThat(total(text, "Opening balance")).as("opening balance of " + m).isEqualTo(balance);
            long in = 0, out = 0;
            for (String row : csv(login, m).substring(CSV_HEADER.length()).lines().toList()) {
                String[] cells = row.split(",");
                in += piasters(cells[3]);
                out += piasters(cells[4]);
                balance += piasters(cells[3]) - piasters(cells[4]);
                assertThat(piasters(cells[5])).as(row).isEqualTo(balance);
            }
            assertThat(total(text, "Money in")).isEqualTo(in);
            assertThat(total(text, "Money out")).isEqualTo(out);
            assertThat(total(text, "Closing balance")).isEqualTo(balance);
        }
        mvc.perform(as(login, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(balance));
    }

    @Test
    void theCurrentMonthRunsUpToTodaySoFar() throws Exception {
        String login = register(alice);
        topUp(login, 100).andExpect(status().isCreated());
        String text = pdf(login, thisMonth());
        LocalDate today = LocalDate.now(CAIRO);
        String name = today.format(DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH));
        assertThat(text).contains(squeezed((today.getDayOfMonth() == 1 ? "" : "1 to ") + name + " so far Opening"));
    }

    @Test
    void aMonthWithoutTransfersStillWorks() throws Exception {
        String login = register(alice);
        addMoney(alice, 123_456, "2026-01-15T10:00");

        assertThat(csv(login, YearMonth.of(2026, 2))).isEqualTo(CSV_HEADER);
        assertThat(pdf(login, YearMonth.of(2026, 2)))
                .contains(squeezed("1 to 28 February 2026 Opening balance 1,234.56 EGP Money in 0.00 EGP "
                        + "Money out 0.00 EGP Closing balance 1,234.56 EGP No transfers this month."))
                .contains(squeezed("Page 1 of 1")).doesNotContain("Description");
    }

    @Test
    void aTransferBackIsItsOwnLineAndMoneyThatNeverMovedIsNotListed() throws Exception {
        String login = register(alice);
        register(bob);
        addMoney(alice, 10_000, "2026-03-01T10:00");
        move(alice, bob, 4_000, "2026-03-02T10:00");
        move(bob, alice, 4_000, "2026-03-03T10:00");
        // A transfer that hasn't moved money has no ledger entries.
        long waiting = db.queryForObject("""
                insert into transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)
                values (?, ?, 7777, gen_random_uuid(), ?) returning id
                """, Long.class, wallet(alice), wallet(bob), Timestamp.from(cairo("2026-03-02T11:00")));
        try {
            assertThat(csv(login, YearMonth.of(2026, 3))).isEqualTo(CSV_HEADER
                    + "2026-03-01,10:00,Added money,100.00,,100.00\r\n"
                    + "2026-03-02,10:00,To " + bob + ",,40.00,60.00\r\n"
                    + "2026-03-03,10:00,From " + bob + ",40.00,,100.00\r\n");
            assertThat(pdf(login, YearMonth.of(2026, 3))).contains(squeezed("From " + bob + " 40.00 100.00"))
                    .doesNotContain("77.77");
        } finally {
            db.update("delete from transfers where id = ?", waiting);
        }
    }

    /** In the words of the activity list. The admin who did it isn't named, in either person's statement. */
    @Test
    void aReversalIsItsOwnLineAndDoesntNameTheAdmin() throws Exception {
        String login = register(alice), bobsLogin = register(bob), admin = newEmail();
        String adminsLogin = registerAdmin(admin);
        long added = idOf(topUp(login, 9_000));
        long payment = idOf(send(login, bob, "4000"));
        reverse(adminsLogin, payment);
        reverse(adminsLogin, added);

        assertThat(descriptionsAndAmounts(csv(login, thisMonth()))).containsExactly("Added money,90.00,,90.00",
                "To " + bob + ",,40.00,50.00", "Reversal: payment to " + bob + ",40.00,,90.00",
                "Reversal: added money,,90.00,0.00");
        assertThat(descriptionsAndAmounts(csv(bobsLogin, thisMonth()))).containsExactly(
                "From " + alice + ",40.00,,40.00", "Reversal: payment from " + alice + ",,40.00,0.00");
        assertThat(pdf(login, thisMonth())).contains(squeezed("Reversal: payment to " + bob + " 40.00 90.00"),
                squeezed("Reversal: added money 90.00 0.00")).doesNotContain(admin);
        assertThat(pdf(bobsLogin, thisMonth())).contains(squeezed("Reversal: payment from " + alice + " 40.00 0.00"))
                .doesNotContain(admin);
    }

    @ParameterizedTest
    @ValueSource(strings = { "=", "+", "-" })
    void noCsvCellCanRunAsAFormula(String first) throws Exception {
        String login = register(alice);
        String other = first + "1+cmd|x!a1." + newEmail();
        register(other);
        addMoney(alice, 1_000, "2026-03-01T10:00");
        move(alice, other, 400, "2026-03-02T10:00");
        move(other, alice, 100, "2026-03-03T10:00");

        String file = csv(login, YearMonth.of(2026, 3));
        assertThat(file).contains(",To " + other + ",", ",From " + other + ",");
        for (String cell : file.split("[,\r\n]+")) {
            assertThat(cell).doesNotStartWith("=").doesNotStartWith("+").doesNotStartWith("-");
        }
    }

    /** Registering refuses these addresses, but the database doesn't. */
    @Test
    void anUnusualAddressNeverBreaksAFile() throws Exception {
        String login = register(alice);
        register(bob);
        String odd = "قرش,\"x\"." + newEmail();
        db.update("update users set email = ? where email = ?", odd, bob);
        addMoney(alice, 1_000, "2026-03-01T10:00");
        move(alice, odd, 400, "2026-03-02T10:00");

        assertThat(csv(login, YearMonth.of(2026, 3)))
                .contains("10:00,\"To " + odd.replace("\"", "\"\"") + "\",,4.00,6.00\r\n");
        assertThat(pdf(login, YearMonth.of(2026, 3))).contains("To???,\"x\".", "4.006.00");
    }

    @Test
    void aLongMonthHasEveryTransferOverSeveralPages() throws Exception {
        String login = register(alice);
        for (int i = 1; i <= 500; i++) {
            move(null, alice, i, cairo("2026-03-01T00:00").plusSeconds(i * 3600L));
        }
        List<String> pages = pages(file(login, YearMonth.of(2026, 3), "pdf"));

        assertThat(pages).hasSizeGreaterThan(5);
        for (int i = 0; i < pages.size(); i++) {
            assertThat(pages.get(i)).contains(squeezed("Date and time Description In (EGP) Out (EGP) Balance (EGP)"),
                    squeezed("Page " + (i + 1) + " of " + pages.size()), squeezed("Times are Cairo time"));
        }
        String text = String.join("", pages);
        long balance = 0;
        for (int i = 1; i <= 500; i++) {
            balance += i;
            assertThat(text).contains(squeezed("Added money " + amount(i) + amount(balance)));
        }
        assertThat(Pattern.compile("Addedmoney").matcher(text).results()).hasSize(500);
        assertThat(csv(login, YearMonth.of(2026, 3)).lines()).hasSize(501);
    }

    /** Loose pages say whose they are. A very long address is cut there, but never on page 1. */
    @Test
    void theLaterPagesNameTheAccountAndTheMonth() throws Exception {
        String login = register(alice);
        addManyTransfers(db, alice, 60);
        List<String> pages = pages(file(login, YearMonth.of(2026, 3), "pdf"));
        assertThat(pages).hasSize(2);
        assertThat(pages.get(1)).contains(alice, "March2026");

        String longest = newEmail().replace("@", "@" + "mail.".repeat(40));
        String longLogin = register(longest);
        addManyTransfers(db, longest, 60);
        pages = pages(file(longLogin, YearMonth.of(2026, 3), "pdf"));
        assertThat(pages.get(0)).contains(longest);
        assertThat(pages.get(1)).contains(longest.substring(0, 60), "...", "March2026").doesNotContain(longest);
    }

    /** Rows are in the order of their times. If the server's clock was set back, money can leave before it arrived. */
    @Test
    void aBalanceBelowZeroHasItsSignInFront() throws Exception {
        String login = register(alice);
        register(bob);
        addMoney(alice, 200_000, "2026-03-01T10:05");
        move(alice, bob, 50, "2026-03-01T10:00");
        move(alice, bob, 123_456, "2026-03-01T10:01");
        assertThat(descriptionsAndAmounts(csv(login, YearMonth.of(2026, 3)))).containsExactly(
                "To " + bob + ",,0.50,-0.50", "To " + bob + ",,1234.56,-1235.06", "Added money,2000.00,,764.94");
        assertThat(pdf(login, YearMonth.of(2026, 3))).contains("0.50-0.50", "1,234.56-1,235.06");
    }

    // ---------- limits ----------

    @Test
    void aMonthWithTooManyTransfersIsRefusedAndNeverCutShort() throws Exception {
        String login = register(alice);
        addManyTransfers(db, alice, 10_000);
        assertThat(csv(login, YearMonth.of(2026, 3)).lines()).hasSize(10_001);
        assertThat(file(login, YearMonth.of(2026, 3), "pdf")).startsWith("%PDF-".getBytes());

        addMoney(alice, 1, "2026-03-31T23:59");
        for (String format : List.of("pdf", "csv")) {
            download(login, "2026-03", format).andExpect(status().isUnprocessableContent())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(header().doesNotExist("Content-Disposition"))
                    .andExpect(jsonPath("$.code").value("STATEMENT_TOO_LONG")).andExpect(jsonPath("$.detail")
                            .value("This month has more than 10,000 transfers, which is too many for one file."));
        }
        csv(login, YearMonth.of(2026, 4));
    }

    @Test
    @Timeout(60)
    void onePersonCanMakeOneFileAtATime() throws Exception {
        String login = register(alice), other = register(bob);
        addMoney(alice, 100, "2026-03-01T10:00");
        addMoney(bob, 100, "2026-03-01T10:00");
        try (var pool = Executors.newCachedThreadPool(); var ledger = new LockedLedger()) {
            var first = pool.submit(() -> statusOf(login));
            ledger.awaitReaders(1);

            pool.submit(() -> download(login, "2026-03", "pdf")).get().andExpect(status().isTooManyRequests())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.code").value("STATEMENT_IN_PROGRESS")).andExpect(jsonPath("$.detail")
                            .value("Another statement of yours is still being prepared. Try again in a moment."));
            var someoneElses = pool.submit(() -> statusOf(other));
            ledger.awaitReaders(2);

            ledger.close();
            assertThat(first.get()).isEqualTo(200);
            assertThat(someoneElses.get()).isEqualTo(200);
        }
        assertThat(statusOf(login)).isEqualTo(200);
    }

    @Test
    @Timeout(60)
    void onlyAFewFilesAreMadeAtOnceAndWaitingHoldsNoConnection() throws Exception {
        List<String> logins = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String email = newEmail();
            logins.add(register(email));
            addMoney(email, 100, "2026-03-01T10:00");
        }
        String late = logins.removeLast();
        var connections = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        try (var pool = Executors.newCachedThreadPool(); var ledger = new LockedLedger()) {
            var made = logins.stream().map(login -> pool.submit(() -> statusOf(login))).toList();
            ledger.awaitReaders(3);
            int inUse = connections.getActiveConnections();

            var refused = pool.submit(() -> download(late, "2026-03", "csv").andReturn().getResponse());
            Thread.sleep(1_000);
            assertThat(refused.isDone()).as("it waits first").isFalse();
            assertThat(connections.getActiveConnections()).isEqualTo(inUse);
            assertThat(refused.get().getStatus()).isEqualTo(503);
            assertThat(refused.get().getContentAsString()).contains("STATEMENTS_BUSY",
                    "Too many statements are being prepared right now. Try again in a moment.");
            // Everything else goes on.
            mvc.perform(as(late, get("/wallets/me"))).andExpect(status().isOk());

            // One that is still waiting when a place comes free gets it.
            var waiting = pool.submit(() -> statusOf(late));
            Thread.sleep(500);
            ledger.close();
            assertThat(waiting.get()).isEqualTo(200);
            for (var file : made) {
                assertThat(file.get()).isEqualTo(200);
            }
        }
    }

    /** More failures than there are places, so one that isn't given back would show. */
    @Test
    @Timeout(60)
    void aFailureGivesThePlaceBack() throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-03-01T10:00");
        for (int i = 0; i < 4; i++) {
            download(login, "2026-01", "pdf").andExpect(status().isNotFound());
        }
        try (var pool = Executors.newCachedThreadPool()) {
            for (int i = 0; i < 4; i++) {
                try (var ledger = new LockedLedger()) {
                    var failing = pool.submit(() -> statusOf(login));
                    ledger.awaitReaders(1);
                    db.queryForList("select pg_cancel_backend(pid) from pg_stat_activity where " + LockedLedger.WAITING);
                    assertThat(failing.get()).isEqualTo(500);
                }
            }
        }
        assertThat(statusOf(login)).isEqualTo(200);
    }

    // ---------- who can have them ----------

    @Test
    void aThirdPersonsStatementHasNothingOfTheirTransfers() throws Exception {
        String carolEmail = newEmail();
        register(alice);
        register(bob);
        String carol = register(carolEmail);
        addMoney(carolEmail, 100, "2026-03-01T10:00");
        addMoney(alice, 88_888, "2026-03-01T10:00");
        move(alice, bob, 55_555, "2026-03-02T10:00");
        String expected = CSV_HEADER + "2026-03-01,10:00,Added money,1.00,,1.00\r\n";

        assertThat(csv(carol, YearMonth.of(2026, 3))).isEqualTo(expected);
        assertThat(pdf(carol, YearMonth.of(2026, 3))).contains(carolEmail).doesNotContain(alice).doesNotContain(bob)
                .doesNotContain("888.88").doesNotContain("555.55");
        for (String name : List.of("wallet", "walletId", "wallet_id", "id", "user", "userId", "email")) {
            for (Object value : List.of(wallet(alice), alice)) {
                assertThat(download(carol, "2026-03", "csv&" + name + "=" + value).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString()).isEqualTo(expected);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "/statements", "/statements/2026-03?format=csv", "/statements/2026-03?format=pdf" })
    void needsALogin(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(as("not.a.token", get(path))).andExpect(status().isUnauthorized());
    }

    @Test
    void aFrozenWalletCanStillDownload() throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-03-01T10:00");
        db.update("update wallets set status = 'FROZEN' where id = ?", wallet(alice));

        months(login).andExpect(status().isOk()).andExpect(jsonPath("$.months[-1]").value("2026-03"));
        assertThat(csv(login, YearMonth.of(2026, 3))).contains("Added money,1.00,,1.00");
        assertThat(pdf(login, YearMonth.of(2026, 3))).contains(squeezed("Closing balance 1.00 EGP"));
    }

    // ---------- only reads ----------

    @Test
    void changesAndLocksNothing() throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-03-01T10:00");
        List<Object> before = rows();
        months(login).andExpect(status().isOk());
        csv(login, YearMonth.of(2026, 3));
        pdf(login, YearMonth.of(2026, 3));
        assertThat(rows()).isEqualTo(before);
    }

    @Test
    @Timeout(30)
    void doesntWaitForATransferThatHoldsTheWallet() throws Exception {
        String login = register(alice);
        addMoney(alice, 100, "2026-03-01T10:00");
        try (Connection transfer = dataSource.getConnection()) {
            transfer.setAutoCommit(false);
            try (var lock = transfer.prepareStatement("select id from wallets where id = ? for update")) {
                lock.setLong(1, wallet(alice));
                lock.executeQuery();
                months(login).andExpect(status().isOk());
                assertThat(csv(login, YearMonth.of(2026, 3))).contains("Added money");
                assertThat(pdf(login, YearMonth.of(2026, 3))).contains(squeezed("Added money"));
            } finally {
                transfer.rollback();
            }
        }
    }

    // ---------- helpers ----------

    /** Nobody can read the ledger until it's closed, so a statement that is being made stays that way. */
    private class LockedLedger implements AutoCloseable {

        static final String WAITING = "datname = current_database() and wait_event_type = 'Lock' "
                + "and query like '%ledger_entries%'";

        private final Connection lock = dataSource.getConnection();

        LockedLedger() throws Exception {
            lock.setAutoCommit(false);
            try (var sql = lock.createStatement()) {
                sql.execute("lock table ledger_entries in access exclusive mode");
            }
        }

        void awaitReaders(int count) throws Exception {
            while (db.queryForObject("select count(*) from pg_stat_activity where " + WAITING, Integer.class) < count) {
                Thread.sleep(20);
            }
        }

        @Override
        public void close() throws Exception {
            if (!lock.isClosed()) {
                lock.rollback();
                lock.close();
            }
        }
    }

    private int statusOf(String login) throws Exception {
        return download(login, "2026-03", "pdf").andReturn().getResponse().getStatus();
    }

    /** Adds 0.01 EGP this many times, all in March 2026. */
    static void addManyTransfers(JdbcTemplate db, String to, int count) {
        db.update("""
                with moved as (
                    insert into transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)
                    select s.id, w.id, 1, gen_random_uuid(), ?::timestamptz + n * interval '1 second'
                    from generate_series(1, ?) n, wallets s, wallets w join users u on u.id = w.user_id
                    where s.type = 'SYSTEM' and u.email = ? returning *),
                entries as (
                    insert into ledger_entries (transfer_id, wallet_id, direction, amount, created_at)
                    select id, from_wallet_id, 'DEBIT', amount, created_at from moved
                    union all select id, to_wallet_id, 'CREDIT', amount, created_at from moved)
                update wallets w set balance = balance + case when type = 'SYSTEM' then -total else total end
                from (select from_wallet_id, to_wallet_id, count(*) total from moved group by 1, 2) sums
                where w.id in (from_wallet_id, to_wallet_id)
                """, Timestamp.from(cairo("2026-03-01T00:00")), count, to);
    }

    private ResultActions months(String login) throws Exception {
        return mvc.perform(as(login, get("/statements")));
    }

    private ResultActions download(String login, String month, String format) throws Exception {
        return mvc.perform(as(login, get("/statements/" + month + "?format=" + format)));
    }

    private byte[] file(String login, YearMonth month, String format) throws Exception {
        return download(login, month.toString(), format).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
    }

    private String csv(String login, YearMonth month) throws Exception {
        return new String(file(login, month, "csv"), StandardCharsets.UTF_8);
    }

    private String pdf(String login, YearMonth month) throws Exception {
        return String.join("", pages(file(login, month, "pdf")));
    }

    /**
     * PDFs hold no spaces between the cells of a table, and a long address goes on in the next line of its cell. So text
     * from them is compared without any white space.
     */
    private static String squeezed(String text) {
        return text.replaceAll("\\s+", "");
    }

    /** The {@link #squeezed} text of each page. */
    private static List<String> pages(byte[] file) throws Exception {
        try (var reader = new PdfReader(file)) {
            var text = new PdfTextExtractor(reader);
            List<String> pages = new ArrayList<>();
            for (int i : IntStream.rangeClosed(1, reader.getNumberOfPages()).toArray()) {
                pages.add(squeezed(text.getTextFromPage(i)));
            }
            return pages;
        }
    }

    private void reverse(String adminsLogin, long transfer) throws Exception {
        mvc.perform(as(adminsLogin, post("/admin/transfers/" + transfer + "/reverse"))).andExpect(status().isCreated());
    }

    private static long idOf(ResultActions answer) throws Exception {
        String json = answer.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(json, "$.id").longValue();
    }

    /** Each row without its date and time, which are now. */
    private static List<String> descriptionsAndAmounts(String csv) {
        return csv.lines().skip(1).map(row -> row.split(",", 3)[2]).toList();
    }

    private static long total(String text, String name) {
        var found = Pattern.compile(squeezed(name) + "([\\d,]+\\.\\d\\d)EGP").matcher(text);
        assertThat(found.find()).as(name + " in " + text).isTrue();
        return piasters(found.group(1));
    }

    private static long piasters(String amount) {
        return amount.isEmpty() ? 0 : Long.parseLong(amount.replaceAll("[,.]", ""));
    }

    private static String amount(long piasters) {
        return String.format(Locale.ROOT, "%,d.%02d", piasters / 100, piasters % 100);
    }

    private static YearMonth thisMonth() {
        return YearMonth.now(CAIRO);
    }

    private static Instant cairo(String time) {
        return LocalDateTime.parse(time).atZone(CAIRO).toInstant();
    }

    private long wallet(String email) {
        return email == null ? db.queryForObject("select id from wallets where type = 'SYSTEM'", Long.class)
                : db.queryForObject("select w.id from wallets w join users u on u.id = w.user_id where u.email = ?",
                        Long.class, email);
    }

    private void addMoney(String to, long amount, String time) {
        move(null, to, amount, time);
    }

    private void move(String from, String to, long amount, String time) {
        move(from, to, amount, cairo(time));
    }

    /** What TransferService writes, at a time in the past. Null is the system wallet. */
    private void move(String from, String to, long amount, Instant at) {
        db.update("""
                with moved as (
                    insert into transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)
                    values (?, ?, ?, ?, ?) returning *),
                entries as (
                    insert into ledger_entries (transfer_id, wallet_id, direction, amount, created_at)
                    select id, from_wallet_id, 'DEBIT', amount, created_at from moved
                    union all select id, to_wallet_id, 'CREDIT', amount, created_at from moved)
                update wallets w set balance = balance + case when w.id = from_wallet_id then -amount else amount end
                from moved where w.id in (from_wallet_id, to_wallet_id)
                """, wallet(from), wallet(to), amount, UUID.randomUUID(), Timestamp.from(at));
    }

    /** Every row with its version: taking a row lock changes xmax, even when no value changes. */
    private List<Object> rows() {
        List<Object> rows = new ArrayList<>();
        for (String table : List.of("wallets", "transfers", "ledger_entries")) {
            rows.addAll(db.queryForList("select t.*, t.xmin::text, t.xmax::text, t.ctid::text from " + table
                    + " t order by id"));
        }
        return rows;
    }
}
