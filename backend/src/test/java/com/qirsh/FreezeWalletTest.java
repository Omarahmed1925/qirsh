package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.aMapWithSize;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class FreezeWalletTest extends ApiTestSupport {

    static final String REASON = "Reported stolen by phone";

    @Autowired JsonMapper json;

    String aliceEmail, bobEmail, adminEmail;
    String alice, bob, admin;

    @BeforeEach
    void people() throws Exception {
        aliceEmail = newEmail();
        bobEmail = newEmail();
        adminEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(bobEmail);
        admin = registerAdmin(adminEmail);
    }

    /** Holds after every test, whatever it did: money is never made or lost, and history explains every balance. */
    @AfterEach
    void booksBalance() {
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
        assertThat(db.queryForList("""
                select w.id from wallets w left join ledger_entries e on e.wallet_id = w.id
                group by w.id
                having w.balance <> coalesce(sum(case e.direction when 'CREDIT' then e.amount else -e.amount end), 0)
                """)).as("wallets whose balance doesn't match their ledger").isEmpty();
    }

    // ---------- freezing and unfreezing ----------

    @Test
    void freezingAndUnfreezingAreRecordedWithTheReasonTheAdminAndTheTime() throws Exception {
        topUp(bob, 1_000);
        long wallet = walletOf(bobEmail);

        freeze(admin, wallet, "  " + REASON + " \n").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(wallet))
                .andExpect(jsonPath("$.email").value(bobEmail))
                .andExpect(jsonPath("$.status").value("FROZEN"))
                .andExpect(jsonPath("$.history", hasSize(1)))
                .andExpect(jsonPath("$.history[0].status").value("FROZEN"))
                .andExpect(jsonPath("$.history[0].reason").value(REASON))
                .andExpect(jsonPath("$.history[0].admin").value(adminEmail));
        assertThat(db.queryForList("""
                select status || ' ' || reason || ' ' || admin_user_id from wallet_status_changes
                where wallet_id = ? and created_at between now() - interval '1 minute' and now()
                """, String.class, wallet)).containsExactly("FROZEN " + REASON + " " + userId(adminEmail));
        send(bob, aliceEmail, "100").andExpect(status().is(422));

        String other = newEmail();
        unfreeze(registerAdmin(other), wallet, "It was a mistake").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.history[*].status", contains("ACTIVE", "FROZEN")))
                .andExpect(jsonPath("$.history[*].reason", contains("It was a mistake", REASON)))
                .andExpect(jsonPath("$.history[*].admin", contains(other, adminEmail)));
        assertThat(changesOf(wallet)).isEqualTo(2);
        send(bob, aliceEmail, "100").andExpect(status().isCreated());
        send(alice, bobEmail, "50").andExpect(status().isCreated());
        topUp(bob, 1).andExpect(status().isCreated());
    }

    @Test
    void aFrozenWalletCantSendReceiveOrBeToppedUp() throws Exception {
        topUp(alice, 1_000);
        topUp(bob, 1_000);
        freeze(admin, walletOf(bobEmail), REASON).andExpect(status().isOk());

        String before = everything();
        send(bob, aliceEmail, "100").andExpect(status().is(422)).andExpect(jsonPath("$.code").value("WALLET_FROZEN"));
        send(alice, bobEmail, "100").andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("RECIPIENT_UNAVAILABLE"))
                .andExpect(jsonPath("$.detail").value("This wallet can't receive money right now."));
        topUp(bob, 100).andExpect(status().is(422)).andExpect(jsonPath("$.code").value("RECIPIENT_UNAVAILABLE"));
        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void repeatingAPaymentFromBeforeTheFreezeReturnsItsFirstResult() throws Exception {
        topUp(bob, 1_000);
        UUID key = UUID.randomUUID();
        String first = send(bob, aliceEmail, "300", key).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        freeze(admin, walletOf(bobEmail), REASON).andExpect(status().isOk());

        String before = everything();
        String repeated = send(bob, aliceEmail, "300", key).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<Integer>read(repeated, "$.id")).isEqualTo(JsonPath.<Integer>read(first, "$.id"));
        assertThat(everything()).isEqualTo(before);
    }

    // ---------- at the same time ----------

    /** Payments from and to the wallet, its freeze in the middle of them, and its balance right after the answer. */
    @RepeatedTest(3)
    @Timeout(120)
    void nothingMovesOnceTheFreezeHasBeenAnswered() throws Exception {
        topUp(alice, 100_000);
        topUp(bob, 100_000);
        long wallet = walletOf(bobEmail);
        var someAreDone = new CountDownLatch(20);
        List<Future<MockHttpServletResponse>> running = new ArrayList<>();
        long afterTheFreeze;
        try (var pool = Executors.newFixedThreadPool(16)) {
            for (int i = 0; i < 120; i++) {
                int n = i;
                running.add(pool.submit(() -> {
                    var answer = switch (n % 3) {
                        case 0 -> send(bob, aliceEmail, "100");
                        case 1 -> send(alice, bobEmail, "70");
                        default -> topUp(bob, 10);
                    };
                    someAreDone.countDown();
                    return answer.andReturn().getResponse();
                }));
            }
            someAreDone.await();
            freeze(admin, wallet, REASON).andExpect(status().isOk());
            afterTheFreeze = balance(bobEmail);
        }

        assertThat(balance(bobEmail)).isEqualTo(afterTheFreeze);
        List<String> results = new ArrayList<>();
        for (var one : running) {
            var answer = one.get();
            results.add(answer.getStatus() == 201 ? "completed" : JsonPath.read(answer.getContentAsString(), "$.code"));
        }
        assertThat(results).containsOnly("completed", "WALLET_FROZEN", "RECIPIENT_UNAVAILABLE");
        assertThat(results).as("some came before the freeze, some after").contains("completed", "WALLET_FROZEN");
    }

    @RepeatedTest(10)
    @Timeout(60)
    void twoAdminsAtOnceChangeItOnce() throws Exception {
        String otherAdmin = registerAdmin(newEmail());
        long wallet = walletOf(bobEmail);

        assertOneWins(allAtOnce(List.of(() -> freeze(admin, wallet, "one"), () -> freeze(otherAdmin, wallet, "two"))),
                "ALREADY_FROZEN");
        assertThat(changesOf(wallet)).isEqualTo(1);
        assertThat(statusOf(wallet)).isEqualTo("FROZEN");

        assertOneWins(allAtOnce(List.of(() -> unfreeze(admin, wallet, "one"), () -> unfreeze(otherAdmin, wallet, "two"))),
                "NOT_FROZEN");
        assertThat(changesOf(wallet)).isEqualTo(2);
        assertThat(statusOf(wallet)).isEqualTo("ACTIVE");
    }

    private static void assertOneWins(List<MockHttpServletResponse> answers, String codeOfTheOther) throws Exception {
        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
        for (var answer : answers) {
            if (answer.getStatus() == 409) {
                assertThat(JsonPath.<String>read(answer.getContentAsString(), "$.code")).isEqualTo(codeOfTheOther);
            }
        }
    }

    // ---------- refusals ----------

    @Test
    void refusesWhatDoesntFitTheWallet() throws Exception {
        long wallet = walletOf(bobEmail);
        assertRefused(unfreezing(admin, wallet, REASON), 409, "NOT_FROZEN", "This wallet isn't frozen.");
        freeze(admin, wallet, REASON).andExpect(status().isOk());
        assertRefused(freezing(admin, wallet, REASON), 409, "ALREADY_FROZEN", "This wallet is already frozen.");
    }

    @Test
    void refusesAWalletThatDoesntExistAndTheSystemWallet() throws Exception {
        long system = db.queryForObject("select id from wallets where type = 'SYSTEM'", Long.class);
        for (long wallet : List.of(system, Long.MAX_VALUE, 0L, -1L)) {
            assertRefused(freezing(admin, wallet, REASON), 404, "WALLET_NOT_FOUND", "This wallet doesn't exist.");
            assertRefused(unfreezing(admin, wallet, REASON), 404, "WALLET_NOT_FOUND", "This wallet doesn't exist.");
        }
    }

    @Test
    void refusesTheAdminsOwnWalletInBothDirections() throws Exception {
        String message = "You can't freeze or unfreeze your own wallet. Ask another admin.";
        registerAdmin(newEmail());
        long own = walletOf(adminEmail);
        assertRefused(freezing(admin, own, REASON), 422, "OWN_WALLET", message);
        freeze(registerAdmin(newEmail()), own, REASON).andExpect(status().isOk());
        // Frozen, they are no admin any more, so they don't even get that far.
        unfreeze(admin, own, REASON).andExpect(status().isUnauthorized());
        assertThat(statusOf(own)).isEqualTo("FROZEN");
    }

    /** The last three have no character that anyone would see. */
    @ParameterizedTest
    @ValueSource(strings = { "", "   ", "\n\t", "\u00a0", "\u200b", "\u3000" })
    void refusesAnEmptyReason(String reason) throws Exception {
        assertReasonRefused(reason, "Enter a reason.");
    }

    @Test
    void refusesAMissingReason() throws Exception {
        long wallet = walletOf(bobEmail);
        for (String body : List.of("{}", "{\"reason\":null}")) {
            assertRefused(() -> mvc.perform(as(admin, post("/admin/wallets/" + wallet + "/freeze"))
                    .contentType(MediaType.APPLICATION_JSON).content(body)), 400, "VALIDATION_FAILED",
                    "Some fields need fixing.");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "two\nlines", "a\ttab", "a\u0000zero", "a\u007fdelete", "a\u0085next line" })
    void refusesControlCharacters(String reason) throws Exception {
        assertReasonRefused(reason, "Use plain text, without tabs or line breaks.");
    }

    @Test
    void aReasonHasAtMost500Characters() throws Exception {
        assertReasonRefused("x".repeat(501), "Use at most 500 characters.");
        long wallet = walletOf(bobEmail);
        // Two units each in Java, and one character for a person and for the database.
        String longest = "\uD83D\uDD12".repeat(500);
        freeze(admin, wallet, " " + longest + " ").andExpect(status().isOk())
                .andExpect(jsonPath("$.history[0].reason").value(longest));
    }

    private void assertReasonRefused(String reason, String message) throws Exception {
        long wallet = walletOf(bobEmail);
        assertRefused(freezing(admin, wallet, reason), 400, "VALIDATION_FAILED", "Some fields need fixing.")
                .andExpect(jsonPath("$.fields.reason").value(message));
        freeze(admin, wallet, REASON).andExpect(status().isOk());
        assertRefused(unfreezing(admin, wallet, reason), 400, "VALIDATION_FAILED", "Some fields need fixing.")
                .andExpect(jsonPath("$.fields.reason").value(message));
        unfreeze(admin, wallet, REASON).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "update wallet_status_changes set reason = 'nothing'",
            "delete from wallet_status_changes",
            "truncate wallet_status_changes" })
    void theDatabaseItselfRefusesToChangeTheHistory(String sql) throws Exception {
        freeze(admin, walletOf(bobEmail), REASON).andExpect(status().isOk());
        assertThatThrownBy(() -> db.execute(sql)).hasMessageContaining("wallet_status_changes is append-only");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "  ", "\n" })
    void theDatabaseItselfRefusesABlankReason(String reason) {
        assertThatThrownBy(() -> db.update("""
                insert into wallet_status_changes (wallet_id, status, reason, admin_user_id) values (?, 'FROZEN', ?, ?)
                """, walletOf(bobEmail), reason, userId(adminEmail)))
                .hasMessageContaining("wallet_status_changes_reason_not_blank");
    }

    // ---------- who may do and see this ----------

    @Test
    void theOwnerIsToldByEmailButNotWhy() throws Exception {
        long wallet = walletOf(bobEmail);
        freeze(admin, wallet, REASON).andExpect(status().isOk());
        assertRefused(freezing(admin, wallet, REASON), 409, "ALREADY_FROZEN", "This wallet is already frozen.");
        unfreeze(admin, wallet, "Found again").andExpect(status().isOk());
        var notices = db.queryForList("select subject, text from notices where email = ? order by id", bobEmail);
        assertThat(notices).extracting(n -> n.get("subject"))
                .containsExactly("Your Qirsh wallet is frozen", "Your Qirsh wallet works again");
        assertThat(notices.toString()).doesNotContain(REASON).doesNotContain("Found again").doesNotContain(adminEmail);
    }

    /** Someone else may be using the account. They keep the powers of a user, which a freeze makes harmless. */
    @Test
    void anAdminWithAFrozenWalletIsNoAdmin() throws Exception {
        String otherEmail = newEmail();
        String other = registerAdmin(otherEmail);
        registerAdmin(newEmail());
        freeze(admin, walletOf(otherEmail), REASON).andExpect(status().isOk());

        mvc.perform(as(other, get("/admin/wallets")).param("email", bobEmail)).andExpect(status().isUnauthorized());
        String again = accessToken(login(otherEmail, PASSWORD).andExpect(status().isOk()));
        mvc.perform(as(again, get("/admin/wallets")).param("email", bobEmail)).andExpect(status().isForbidden());
        unfreeze(again, walletOf(bobEmail), REASON).andExpect(status().isForbidden());
        mvc.perform(as(again, get("/wallets/me"))).andExpect(jsonPath("$.status").value("FROZEN"));

        unfreeze(admin, walletOf(otherEmail), REASON).andExpect(status().isOk());
        String back = accessToken(login(otherEmail, PASSWORD).andExpect(status().isOk()));
        mvc.perform(as(back, get("/admin/wallets")).param("email", bobEmail)).andExpect(status().isOk());
    }

    /** Otherwise one dishonest admin could freeze all others, and nobody would be left to undo it. */
    @Test
    void twoOtherAdminsAlwaysStay() throws Exception {
        db.update("update users set role = 'USER' where email <> ?", adminEmail);
        String secondEmail = newEmail(), thirdEmail = newEmail();
        String second = registerAdmin(secondEmail);
        String third = registerAdmin(thirdEmail);
        long before = db.queryForObject("select coalesce(max(id), 0) from notices", Long.class);

        // Each of them freezes the next one at the same time.
        var answers = allAtOnce(List.of(freezing(admin, walletOf(secondEmail), REASON),
                freezing(second, walletOf(thirdEmail), REASON), freezing(third, walletOf(adminEmail), REASON)));

        assertThat(answers).filteredOn(a -> a.getStatus() == 200).hasSize(1);
        assertThat(answers).filteredOn(a -> a.getStatus() != 200).hasSize(2)
                .allSatisfy(a -> assertThat(a.getStatus()).isIn(401, 422));
        assertThat(db.queryForObject("select count(*) from wallets w join users u on u.id = w.user_id "
                + "where u.role = 'ADMIN' and w.status = 'ACTIVE'", Long.class)).isEqualTo(2);
        assertThat(db.queryForList("select text from notices where id > ? and subject = 'An admin''s wallet was frozen'",
                String.class, before)).as("both others hear of it").hasSize(2)
                .allSatisfy(text -> assertThat(text).contains("froze the wallet of").doesNotContain(REASON));
    }

    @Test
    void onlyAdminsGetIn() throws Exception {
        long wallet = walletOf(bobEmail);
        String before = everything();
        String body = "{\"reason\":\"" + REASON + "\"}";
        for (String action : List.of("freeze", "unfreeze")) {
            String path = "/admin/wallets/" + wallet + "/" + action;
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
            mvc.perform(as(alice, post(path)).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mvc.perform(get("/admin/wallets").param("email", bobEmail)).andExpect(status().isUnauthorized());
        mvc.perform(as(bob, get("/admin/wallets")).param("email", bobEmail)).andExpect(status().isForbidden());
        assertThat(everything()).isEqualTo(before);
    }

    @Test
    void theOwnerSeesTheirFrozenWalletButNotWhyOrByWhom() throws Exception {
        topUp(bob, 700);
        freeze(admin, walletOf(bobEmail), REASON).andExpect(status().isOk());

        mvc.perform(as(bob, get("/wallets/me"))).andExpect(status().isOk())
                .andExpect(jsonPath("$", aMapWithSize(5)))
                .andExpect(jsonPath("$.balance").value(700))
                .andExpect(jsonPath("$.status").value("FROZEN"))
                .andExpect(content().string(Matchers.not(Matchers.containsString(REASON))))
                .andExpect(content().string(Matchers.not(Matchers.containsString(adminEmail))));
        mvc.perform(as(bob, get("/transfers"))).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(1)));
        login(bobEmail, PASSWORD).andExpect(status().isOk());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void theReasonIsNeverLogged(CapturedOutput log) throws Exception {
        long wallet = walletOf(bobEmail);
        freeze(admin, wallet, REASON).andExpect(status().isOk());
        freeze(admin, wallet, REASON).andExpect(status().isConflict());
        unfreeze(admin, wallet, REASON + "\n" + REASON).andExpect(status().isBadRequest());
        assertThat(log.getAll()).doesNotContain(REASON);
    }

    // ---------- looking up ----------

    @Test
    void findsAWalletByEmailInAnyLetterCaseWithoutItsBalance() throws Exception {
        topUp(bob, 123_456);
        freeze(admin, walletOf(aliceEmail), "about someone else").andExpect(status().isOk());
        freeze(admin, walletOf(bobEmail), REASON).andExpect(status().isOk());

        find(" " + bobEmail.toUpperCase() + " ").andExpect(status().isOk())
                .andExpect(jsonPath("$", Matchers.<Map<String, Object>>allOf(aMapWithSize(5),
                        Matchers.not(Matchers.hasKey("balance")))))
                .andExpect(jsonPath("$.id").value(walletOf(bobEmail)))
                .andExpect(jsonPath("$.email").value(bobEmail))
                .andExpect(jsonPath("$.status").value("FROZEN"))
                .andExpect(jsonPath("$.history", hasSize(1)))
                .andExpect(jsonPath("$.history[0].reason").value(REASON))
                .andExpect(jsonPath("$.history[0].admin").value(adminEmail))
                .andExpect(jsonPath("$.history[0].createdAt").isNotEmpty())
                .andExpect(jsonPath("$.hasOlder").value(false));
        find(adminEmail).andExpect(status().isOk()).andExpect(jsonPath("$.history", hasSize(0)));
    }

    /** Someone may have typed in an address that isn't theirs. Until its link is used, nobody has that account. */
    @Test
    void doesntFindAnEmailWithoutAnAccount() throws Exception {
        String unverified = newEmail();
        askForLink(unverified).andExpect(status().isAccepted());
        for (String email : List.of(newEmail(), unverified, "", "not an email")) {
            find(email).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"))
                    .andExpect(jsonPath("$.detail").value("Nobody has an account with this email."));
        }
    }

    @ParameterizedTest
    @CsvSource({ "100, false", "101, true" })
    void showsTheNewest100Changes(int changes, boolean hasOlder) throws Exception {
        db.update("""
                insert into wallet_status_changes (wallet_id, status, reason, admin_user_id)
                select ?, case n % 2 when 1 then 'FROZEN' else 'ACTIVE' end, 'number ' || n, ?
                from generate_series(1, ?) n order by n
                """, walletOf(bobEmail), userId(adminEmail), changes);
        find(bobEmail).andExpect(jsonPath("$.history", hasSize(100)))
                .andExpect(jsonPath("$.history[0].reason").value("number " + changes))
                .andExpect(jsonPath("$.hasOlder").value(hasOlder));
    }

    // ---------- helpers ----------

    private ResultActions find(String email) throws Exception {
        return mvc.perform(as(admin, get("/admin/wallets")).param("email", email));
    }

    private ResultActions freeze(String token, long wallet, String reason) throws Exception {
        return change(token, wallet, "freeze", reason);
    }

    private ResultActions unfreeze(String token, long wallet, String reason) throws Exception {
        return change(token, wallet, "unfreeze", reason);
    }

    private ResultActions change(String token, long wallet, String action, String reason) throws Exception {
        return mvc.perform(as(token, post("/admin/wallets/" + wallet + "/" + action))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("reason", reason))));
    }

    private Callable<ResultActions> freezing(String token, long wallet, String reason) {
        return () -> freeze(token, wallet, reason);
    }

    private Callable<ResultActions> unfreezing(String token, long wallet, String reason) {
        return () -> unfreeze(token, wallet, reason);
    }

    /** Refused with this code and message, and nothing at all was written. */
    private ResultActions assertRefused(Callable<ResultActions> request, int status, String code, String message)
            throws Exception {
        String before = everything();
        ResultActions answer = request.call().andExpect(status().is(status))
                .andExpect(jsonPath("$.code").value(code)).andExpect(jsonPath("$.detail").value(message));
        assertThat(everything()).isEqualTo(before);
        return answer;
    }

    private String everything() {
        return db.queryForObject("""
                select (select count(*) from transfers) || ' ' || (select count(*) from ledger_entries) || ' '
                    || (select count(*) from wallet_status_changes) || ' '
                    || (select string_agg(id || ':' || balance || ':' || status, ',' order by id) from wallets)
                """, String.class);
    }

    private long userId(String email) {
        return db.queryForObject("select id from users where email = ?", Long.class, email);
    }

    private long walletOf(String email) {
        return db.queryForObject("select id from wallets where user_id = ?", Long.class, userId(email));
    }

    private long balance(String email) {
        return db.queryForObject("select balance from wallets where user_id = ?", Long.class, userId(email));
    }

    private String statusOf(long wallet) {
        return db.queryForObject("select status from wallets where id = ?", String.class, wallet);
    }

    private long changesOf(long wallet) {
        return db.queryForObject("select count(*) from wallet_status_changes where wallet_id = ?", Long.class, wallet);
    }

    /** Runs each on its own thread, released together. */
    private static List<MockHttpServletResponse> allAtOnce(List<Callable<ResultActions>> requests) throws Exception {
        var start = new CyclicBarrier(requests.size());
        try (var pool = Executors.newFixedThreadPool(requests.size())) {
            List<Future<MockHttpServletResponse>> running = new ArrayList<>();
            for (var request : requests) {
                running.add(pool.submit(() -> {
                    start.await();
                    return request.call().andReturn().getResponse();
                }));
            }
            List<MockHttpServletResponse> answers = new ArrayList<>();
            for (var answer : running) {
                answers.add(answer.get());
            }
            return answers;
        }
    }
}
