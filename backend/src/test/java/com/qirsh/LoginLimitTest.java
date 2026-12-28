package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

/**
 * Five wrong passwords from one place make an email wait 15 minutes there, so nobody can guess at full speed. Everywhere
 * else its owner can still log in, until there are fifty.
 */
@IntegrationTest
class LoginLimitTest extends ApiTestSupport {

    private static final String WRONG = "wrong password";
    private static final Duration WAIT = Duration.ofMinutes(15);

    @Test
    void theFifthWrongPasswordStartsTheWait() throws Exception {
        String email = newEmail();
        register(email);
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG));
        }
        assertMustWait(login(email, WRONG));
    }

    @Test
    void theRightPasswordIsRefusedDuringTheWait() throws Exception {
        String email = newEmail();
        register(email);
        startWait(email);
        assertMustWait(login(email, PASSWORD)).andExpect(jsonPath("$.accessToken").doesNotExist());
    }

    @ParameterizedTest
    @CsvSource({ "0, 900, 15 minutes", "270, 630, 11 minutes", "790, 110, 2 minutes", "850, 50, 1 minute" })
    void saysHowLongToWait(int secondsLater, int mostSecondsLeft, String inWords) throws Exception {
        String email = newEmail();
        startWait(email);
        letTimePass(email, Duration.ofSeconds(secondsLater));

        var response = assertMustWait(login(email, WRONG))
                .andExpect(jsonPath("$.detail").value("Too many wrong passwords. Try again in " + inWords + "."))
                .andReturn().getResponse();

        int seconds = JsonPath.read(response.getContentAsString(), "$.retryAfterSeconds");
        // The test itself takes a moment, so a few seconds less is right too.
        assertThat(seconds).isBetween(mostSecondsLeft - 20, mostSecondsLeft);
        assertThat(response.getHeader("Retry-After")).isEqualTo(String.valueOf(seconds));
    }

    /** The answer that starts the wait already says how long it is. */
    @Test
    void theFifthAnswerCarriesTheWholeWait() throws Exception {
        String email = newEmail();
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG)).andExpect(header().doesNotExist("Retry-After"))
                    .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist());
        }
        var response = assertMustWait(login(email, WRONG))
                .andExpect(jsonPath("$.detail").value("Too many wrong passwords. Try again in 15 minutes."))
                .andReturn().getResponse();
        int seconds = JsonPath.read(response.getContentAsString(), "$.retryAfterSeconds");
        assertThat(seconds).isBetween(880, 900);
        assertThat(response.getHeader("Retry-After")).isEqualTo(String.valueOf(seconds));
    }

    @Test
    void triesDuringTheWaitDontMakeItLonger() throws Exception {
        String email = newEmail();
        register(email);
        startWait(email);
        letTimePass(email, Duration.ofMinutes(10));
        var before = allAttempts();

        for (String password : List.of(WRONG, PASSWORD, WRONG)) {
            assertMustWait(login(email, password));
        }

        assertThat(allAttempts()).isEqualTo(before);
        letTimePass(email, Duration.ofMinutes(5));
        login(email, PASSWORD).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void afterTheWaitThereAreFiveNewTries(boolean rightPasswordFirst) throws Exception {
        String email = newEmail();
        register(email);
        startWait(email);
        letTimePass(email, WAIT.minusSeconds(30));
        assertMustWait(login(email, PASSWORD));
        letTimePass(email, Duration.ofSeconds(30));

        if (rightPasswordFirst) {
            login(email, PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").isNotEmpty());
        }
        startWait(email);
    }

    @Test
    void loggingInClearsTheCount() throws Exception {
        String email = newEmail();
        register(email);
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG));
        }
        login(email, PASSWORD).andExpect(status().isOk());
        startWait(email);
    }

    @Test
    void wrongPasswordsAreForgottenAfterFifteenMinutes() throws Exception {
        String email = newEmail();
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG));
        }
        letTimePass(email, WAIT.plusSeconds(1));
        startWait(email);
    }

    /** The 15 minutes run from the last wrong password, not from the first. */
    @Test
    void slowGuessesStillAddUp() throws Exception {
        String email = newEmail();
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG));
            letTimePass(email, Duration.ofMinutes(14));
        }
        assertMustWait(login(email, WRONG));
    }

    @Test
    @Timeout(60)
    void guessesAtTheSameTimeDontGetThrough() throws Exception {
        String email = newEmail();
        register(email);

        var answers = atOnce(20, () -> login(email, WRONG));

        assertThat(answers).filteredOn(a -> a.equals("401 BAD_CREDENTIALS")).hasSize(4);
        assertThat(answers).filteredOn(a -> a.equals("429 TOO_MANY_LOGINS")).hasSize(16);
    }

    @Test
    void theLimitDoesntRevealWhoHasAnAccount() throws Exception {
        String known = newEmail(), unknown = newEmail();
        register(known);
        for (int i = 1; i <= 7; i++) {
            var toKnown = login(known, WRONG).andReturn().getResponse();
            var toUnknown = login(unknown, WRONG).andReturn().getResponse();

            assertThat(toKnown.getStatus()).isEqualTo(toUnknown.getStatus()).isEqualTo(i < 5 ? 401 : 429);
            assertThat(toKnown.getHeaderNames()).isEqualTo(toUnknown.getHeaderNames());
            Map<String, Object> knownBody = JsonPath.read(toKnown.getContentAsString(), "$");
            Map<String, Object> unknownBody = JsonPath.read(toUnknown.getContentAsString(), "$");
            assertThat(knownBody.keySet()).isEqualTo(unknownBody.keySet());
            // The two are asked one after the other, so only the seconds left may differ.
            knownBody.remove("retryAfterSeconds");
            unknownBody.remove("retryAfterSeconds");
            assertThat(knownBody).isEqualTo(unknownBody);
        }
    }

    @Test
    void anEmailCountsTheSameHoweverItIsTypedAndOthersAreLeftAlone() throws Exception {
        String email = newEmail(), other = newEmail();
        register(email);
        register(other);
        assertWrong(login(email, WRONG));
        assertWrong(login(email.toUpperCase(), WRONG));
        assertWrong(login("  " + email, WRONG));
        assertWrong(login(email + " ", WRONG));
        assertMustWait(login(" " + email.toUpperCase() + " ", WRONG));
        assertMustWait(login(email, PASSWORD));

        login(other, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void someoneAlreadyLoggedInCanStillPay() throws Exception {
        String email = newEmail(), bob = newEmail();
        String token = register(email);
        register(bob);
        startWait(email);

        mvc.perform(as(token, get("/wallets/me"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email));
        topUp(token, 1_000).andExpect(status().isCreated());
        send(token, bob, "400").andExpect(status().isCreated());
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    /** For a new address, and for an account from before addresses were checked. */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void anEmailedLinkWorksDuringTheWaitAndEndsIt(boolean hasOldAccount) throws Exception {
        String email = newEmail(), newPassword = "battery staple";
        if (hasOldAccount) {
            register(email);
            db.update("update users set email_verified_at = null where email = ?", email);
            db.update("delete from sent_emails where email = ?", email);
        }
        startWait(email);

        verify(linkFor(email), newPassword).andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());

        login(email, newPassword).andExpect(status().isOk());
        startWait(email);
    }

    @Test
    void aStrangerWhoGuessesDoesntLockTheOwnerOut() throws Exception {
        String email = newEmail(), stranger = newIp(), home = newIp();
        register(email);
        for (int i = 1; i <= 5; i++) {
            login(email, WRONG, stranger);
        }
        assertMustWait(login(email, PASSWORD, stranger));
        login(email, PASSWORD, home).andExpect(status().isOk());
        assertMustWait(login(email, PASSWORD, stranger));
    }

    /** One home has all the addresses that begin with the same 64 bits, and what isn't an address is one place. */
    @ParameterizedTest
    @CsvSource({ "2001:db8:1:2::1, 2001:db8:1:2:ffff::9, 2001:db8:1:3::1", "nonsense, unknown, 192.0.2.1" })
    void addressesOfOneHomeCountTogether(String first, String second, String other) throws Exception {
        String email = newEmail();
        register(email);
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG, i % 2 == 0 ? first : second));
        }
        assertMustWait(login(email, WRONG, first));
        assertMustWait(login(email, PASSWORD, second));
        login(email, PASSWORD, other).andExpect(status().isOk());
    }

    /** Someone with many addresses gets fifty tries in total, and a new password still ends the wait. */
    @Test
    void fiftyWrongPasswordsFromEverywhereStartAWaitForEveryone() throws Exception {
        String email = newEmail(), newPassword = "battery staple";
        register(email);
        for (int i = 1; i <= 49; i++) {
            assertWrong(login(email, WRONG, newIp()));
        }
        assertMustWait(login(email, WRONG, newIp()));
        assertMustWait(login(email, PASSWORD, newIp()));

        db.update("update sent_emails set sent_at = sent_at - interval '2 minutes' where email = ?", email);
        verify(linkFor(email), newPassword).andExpect(status().isOk());
        login(email, newPassword, newIp()).andExpect(status().isOk());
    }

    /** The person chose it on their phone, and goes back to the computer where they guessed. */
    @Test
    void aNewPasswordEndsTheWaitEverywhere() throws Exception {
        String email = newEmail(), computer = newIp(), other = newIp(), newPassword = "battery staple";
        register(email);
        for (String ip : List.of(computer, other)) {
            for (int i = 1; i <= 5; i++) {
                login(email, WRONG, ip);
            }
            assertMustWait(login(email, PASSWORD, ip));
        }
        db.update("update sent_emails set sent_at = sent_at - interval '2 minutes' where email = ?", email);
        verify(linkFor(email), newPassword).andExpect(status().isOk());
        for (String ip : List.of(computer, other)) {
            login(email, newPassword, ip).andExpect(status().isOk());
        }
    }

    /** The lock for one email makes these take turns, and none of them may fail. */
    @Test
    @Timeout(60)
    void rightPasswordsAtTheSameTimeAllWork() throws Exception {
        String email = newEmail();
        register(email);
        assertThat(atOnce(4, () -> login(email, PASSWORD))).containsOnly("200");
    }

    @Test
    void anEmptyFieldIsntATry() throws Exception {
        String email = newEmail();
        long rows = rows();
        for (int i = 1; i <= 6; i++) {
            assertInvalid(login(email, ""));
            assertInvalid(login("", WRONG));
            assertInvalid(login("   ", WRONG));
        }
        assertThat(rows()).isEqualTo(rows);
        startWait(email);
        assertInvalid(login(email, ""));
    }

    @Test
    void aVeryLongEmailIsCountedLikeAnyOther() throws Exception {
        startWait("a".repeat(10_000 - "@test.example".length()) + "@test.example");
    }

    @Test
    void storesNeitherTheEmailNorThePassword() throws Exception {
        String email = newEmail();
        login(email, WRONG);
        Map<String, Object> row = attempts(email);
        assertThat(row).containsOnlyKeys("email_hash", "wrong_passwords", "last_wrong_at");
        assertThat(row.toString()).doesNotContain(email).doesNotContain(WRONG);
        assertThat(row.get("email_hash").toString()).matches("[0-9a-f]{64}");
        assertThat(allAttempts().toString()).doesNotContain(email).doesNotContain(WRONG).doesNotContain("127.0.0.1");
    }

    // ---------- helpers ----------

    /** Uses up all five tries. Fails if the email didn't have five left. */
    private void startWait(String email) throws Exception {
        for (int i = 1; i <= 4; i++) {
            assertWrong(login(email, WRONG));
        }
        assertMustWait(login(email, WRONG));
    }

    private static ResultActions assertWrong(ResultActions answer) throws Exception {
        return answer.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
    }

    private static ResultActions assertMustWait(ResultActions answer) throws Exception {
        return answer.andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("TOO_MANY_LOGINS"));
    }

    private static ResultActions assertInvalid(ResultActions answer) throws Exception {
        return answer.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    /**
     * Moves every wrong password into the past, as if time had passed. The rows per place can't be told apart from here,
     * and every test has its own emails.
     */
    private void letTimePass(String email, Duration time) {
        assertThat(attempts(email)).isNotEmpty();
        db.update("update login_attempts set last_wrong_at = last_wrong_at - make_interval(secs => ?)",
                (double) time.toSeconds());
    }

    private List<Map<String, Object>> allAttempts() {
        return db.queryForList("select * from login_attempts order by email_hash");
    }

    private Map<String, Object> attempts(String email) {
        return db.queryForMap("select * from login_attempts where email_hash = "
                + "encode(sha256(convert_to(?, 'UTF8')), 'hex')", email);
    }

    private long rows() {
        return db.queryForObject("select count(*) from login_attempts", Long.class);
    }

    /** Sends n requests released together. Returns the status and code of each. */
    private static List<String> atOnce(int n, Callable<ResultActions> call) throws Exception {
        try (var pool = Executors.newFixedThreadPool(n)) {
            var start = new CyclicBarrier(n);
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    var response = call.call().andReturn().getResponse();
                    return response.getStatus() == 200 ? "200" : response.getStatus() + " " + JsonPath.read(response.getContentAsString(), "$.code");
                }));
            }
            List<String> answers = new ArrayList<>();
            for (var future : futures) {
                answers.add(future.get());
            }
            return answers;
        }
    }
}
