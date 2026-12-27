package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class ApiTest extends ApiTestSupport {

    /** The definition of done for phase 1. */
    @Test
    void twoPeopleCanRegisterTopUpAndSendMoney() throws Exception {
        String aliceEmail = newEmail(), bobEmail = newEmail();
        String alice = register(aliceEmail), bob = register(bobEmail);

        topUp(alice, 50_000).andExpect(status().isCreated()).andExpect(jsonPath("$.kind").value("TOP_UP"));
        send(alice, bobEmail, "15000").andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("SENT"))
                .andExpect(jsonPath("$.counterparty").value(bobEmail))
                .andExpect(jsonPath("$.amount").value(15_000));

        mvc.perform(as(alice, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(35_000))
                .andExpect(jsonPath("$.email").value(aliceEmail)).andExpect(jsonPath("$.currency").value("EGP"));
        mvc.perform(as(bob, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(15_000));

        mvc.perform(as(alice, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].kind").value("SENT"))
                .andExpect(jsonPath("$.items[1].kind").value("TOP_UP"))
                .andExpect(jsonPath("$.items[1].counterparty").isEmpty());
        mvc.perform(as(bob, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].kind").value("RECEIVED"))
                .andExpect(jsonPath("$.items[0].counterparty").value(aliceEmail));
    }

    @Test
    void aThirdPersonSeesNothingOfTheirTransfers() throws Exception {
        String bobEmail = newEmail();
        String alice = register(newEmail());
        register(bobEmail);
        String carol = register(newEmail());
        topUp(alice, 1_000);
        send(alice, bobEmail, "500").andExpect(status().isCreated());

        mvc.perform(as(carol, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(as(carol, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = { "/wallets/me", "/transfers" })
    void needsALogin(String path) throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get(path).header("Authorization", "Bearer not.a.token")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void logsInWithAnyLetterCaseAndRefusesAWrongPassword() throws Exception {
        String email = newEmail();
        register(email);
        login(email.toUpperCase(), PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());

        login(email, "wrong password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
        // Same answer for an email that doesn't exist, so logins don't reveal who has an account.
        login(newEmail(), PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
    }

    @Test
    void aSuspendedUserIsLockedOutAtOnce() throws Exception {
        String email = newEmail();
        String token = register(email);
        db.update("update users set status = 'SUSPENDED' where email = ?", email);
        login(email, PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
        // The login they already had stops working too.
        topUp(token, 100).andExpect(status().isUnauthorized());
        mvc.perform(as(token, get("/wallets/me"))).andExpect(status().isUnauthorized());
    }

    /** A removed admin loses access on their next request, and a new one has to log in again. */
    @Test
    void aRoleChangeEndsTheLoginAtOnce() throws Exception {
        String email = newEmail();
        String asUser = register(email);
        mvc.perform(as(asUser, get("/admin/transfers"))).andExpect(status().isForbidden());

        db.update("update users set role = 'ADMIN' where email = ?", email);
        mvc.perform(as(asUser, get("/admin/transfers"))).andExpect(status().isUnauthorized());
        mvc.perform(as(asUser, get("/wallets/me"))).andExpect(status().isUnauthorized());
        String asAdmin = accessToken(login(email, PASSWORD).andExpect(status().isOk()));
        mvc.perform(as(asAdmin, get("/admin/transfers"))).andExpect(status().isOk());

        db.update("update users set role = 'USER' where email = ?", email);
        mvc.perform(as(asAdmin, get("/admin/transfers"))).andExpect(status().isUnauthorized());
        String asUserAgain = accessToken(login(email, PASSWORD).andExpect(status().isOk()));
        mvc.perform(as(asUserAgain, get("/admin/transfers"))).andExpect(status().isForbidden());
    }

    @Test
    void nobodyBecomesAnAdminThroughTheApi() throws Exception {
        String email = newEmail();
        String role = "\"role\":\"ADMIN\"";
        postJson("/auth/register", "{\"email\":\"%s\",%s}".formatted(email, role)).andExpect(status().isAccepted());
        String link = mail.sentTo(email).getLast().token();
        String verified = accessToken(postJson("/auth/verify",
                "{\"token\":\"%s\",\"password\":\"%s\",%s}".formatted(link, PASSWORD, role)).andExpect(status().isOk()));
        String loggedIn = accessToken(postJson("/auth/login",
                "{\"email\":\"%s\",\"password\":\"%s\",%s}".formatted(email, PASSWORD, role)).andExpect(status().isOk()));

        for (String token : new String[] { verified, loggedIn }) {
            mvc.perform(as(token, get("/admin/transfers"))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(db.queryForObject("select role from users where email = ?", String.class, email)).isEqualTo("USER");
    }

    private ResultActions postJson(String path, String json) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void refusesBadRegistrations() throws Exception {
        askForLink("nope").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.email").isNotEmpty());
        askForLink("").andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.email").isNotEmpty());
        askForLink("a.".repeat(50_000) + "@test.example").andExpect(status().isBadRequest());
        askForLink("a".repeat(250) + "@test.example").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.email").isNotEmpty());
    }

    @ParameterizedTest
    @CsvSource({ "0, VALIDATION_FAILED", "-5, VALIDATION_FAILED", "100000001, VALIDATION_FAILED",
            "null, VALIDATION_FAILED", "10.75, BAD_REQUEST", "99999999999999999999, BAD_REQUEST" })
    void refusesBadAmountsWithoutRoundingThem(String amount, String code) throws Exception {
        String bobEmail = newEmail();
        register(bobEmail);
        String alice = register(newEmail());
        topUp(alice, 1_000);

        send(alice, bobEmail, amount).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(code));
        mvc.perform(as(alice, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(1_000));
    }

    @Test
    void explainsWhyATransferWasRefused() throws Exception {
        String aliceEmail = newEmail(), bobEmail = newEmail();
        String alice = register(aliceEmail);
        register(bobEmail);

        send(alice, bobEmail, "1").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"));
        send(alice, aliceEmail, "1").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("SAME_WALLET"));
        send(alice, newEmail(), "1").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RECIPIENT_NOT_FOUND"));
        mvc.perform(as(alice, post("/transfers")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"toEmail\":\"%s\",\"amount\":1}".formatted(bobEmail)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_HEADER"));
    }

    @Test
    void retryingATopUpWithTheSameKeyAddsMoneyOnce() throws Exception {
        String alice = register(newEmail());
        var request = as(alice, post("/wallets/me/top-up")).header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":700}");
        mvc.perform(request).andExpect(status().isCreated());
        mvc.perform(request).andExpect(status().isCreated());
        mvc.perform(as(alice, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(700));
    }

    /** The app keeps a payment's key across logins, so a retry can arrive with a new token while the first still runs. */
    @Test
    @Timeout(60)
    void theSameTransferFromTwoLoginsAtOnceMovesMoneyOnce() throws Exception {
        String aliceEmail = newEmail(), bobEmail = newEmail();
        String firstLogin = register(aliceEmail);
        String bob = register(bobEmail);
        topUp(firstLogin, 1_000).andExpect(status().isCreated());
        String secondLogin;
        do { // Two logins in the same second get the same token.
            secondLogin = accessToken(login(aliceEmail, PASSWORD).andExpect(status().isOk()));
        } while (secondLogin.equals(firstLogin));

        UUID key = UUID.randomUUID();
        var start = new CyclicBarrier(2);
        long first, second;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(sendTogether(start, firstLogin, bobEmail, 400, key));
            var other = pool.submit(sendTogether(start, secondLogin, bobEmail, 400, key));
            first = one.get();
            second = other.get();
        }

        assertThat(second).isEqualTo(first);
        assertThat(db.queryForList(
                "select direction || ' ' || amount from ledger_entries where transfer_id = ? order by direction",
                String.class, first)).containsExactly("CREDIT 400", "DEBIT 400");
        mvc.perform(as(secondLogin, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(600));
        mvc.perform(as(bob, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(400));
        mvc.perform(as(secondLogin, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(2)));
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    /** The app lets a repeat through above the balance. It relies on the key being looked up before the balance. */
    @Test
    @Timeout(60)
    void repeatingATransferThatTookMostOfTheBalanceReturnsTheFirstOne() throws Exception {
        String bobEmail = newEmail();
        String alice = register(newEmail()), bob = register(bobEmail);
        topUp(alice, 90_000).andExpect(status().isCreated());
        UUID key = UUID.randomUUID();
        long first = sentId(send(alice, bobEmail, "70000", key));

        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(sendTogether(start, alice, bobEmail, 70_000, key));
            var other = pool.submit(sendTogether(start, alice, bobEmail, 70_000, key));
            assertThat(one.get()).isEqualTo(first);
            assertThat(other.get()).isEqualTo(first);
        }
        assertBalances(alice, 20_000, bob, 70_000);
    }

    /** The app deletes a key that gets this answer, and the next try carries a new one. */
    @Test
    void aKeyOfAnotherTransferMovesNothingAndANewKeyMovesTheMoneyOnce() throws Exception {
        String bobEmail = newEmail();
        String alice = register(newEmail()), bob = register(bobEmail);
        topUp(alice, 90_000).andExpect(status().isCreated());
        UUID used = UUID.randomUUID();
        send(alice, bobEmail, "10000", used).andExpect(status().isCreated());

        send(alice, bobEmail, "20000", used).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertBalances(alice, 80_000, bob, 10_000);

        send(alice, bobEmail, "20000", UUID.randomUUID()).andExpect(status().isCreated());
        assertBalances(alice, 60_000, bob, 30_000);
    }

    private void assertBalances(String one, long onesBalance, String other, long othersBalance) throws Exception {
        mvc.perform(as(one, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(onesBalance));
        mvc.perform(as(other, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(othersBalance));
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    private static long sentId(ResultActions answer) throws Exception {
        String json = answer.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(json, "$.id").longValue();
    }

    /** Sends once the other one is ready too. Returns the transfer's id. */
    private Callable<Long> sendTogether(CyclicBarrier start, String token, String toEmail, long amount, UUID key) {
        return () -> {
            start.await();
            return sentId(send(token, toEmail, String.valueOf(amount), key));
        };
    }

    @Test
    void pagesThroughTransfers() throws Exception {
        String alice = register(newEmail());
        for (int i = 1; i <= 3; i++) {
            topUp(alice, i);
        }
        mvc.perform(as(alice, get("/transfers?size=2"))).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].amount").value(3)).andExpect(jsonPath("$.hasMore").value(true));
        mvc.perform(as(alice, get("/transfers?size=2&page=1"))).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.totalItems").value(3)).andExpect(jsonPath("$.hasMore").value(false));
        mvc.perform(as(alice, get("/transfers?size=1000"))).andExpect(status().isBadRequest());
    }

    @Test
    void docsAndHealthArePublic() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/transfers'].post").exists())
                .andExpect(jsonPath("$.paths['/wallets/me/top-up'].post").exists());
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }
}
