package com.qirsh;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class ApiTest {

    private static final String PASSWORD = "correct horse";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;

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
        auth("login", email.toUpperCase(), PASSWORD).andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());

        auth("login", email, "wrong password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
        // Same answer for an email that doesn't exist, so logins don't reveal who has an account.
        auth("login", newEmail(), PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
    }

    @Test
    void aSuspendedUserIsLockedOutAtOnce() throws Exception {
        String email = newEmail();
        String token = register(email);
        db.update("update users set status = 'SUSPENDED' where email = ?", email);
        auth("login", email, PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
        // The login they already had stops working too.
        topUp(token, 100).andExpect(status().isUnauthorized());
        mvc.perform(as(token, get("/wallets/me"))).andExpect(status().isUnauthorized());
    }

    @Test
    void refusesBadRegistrations() throws Exception {
        String email = newEmail();
        register(email);
        auth("register", email.toUpperCase(), PASSWORD).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));
        auth("register", "nope", "short").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.email").isNotEmpty())
                .andExpect(jsonPath("$.fields.password").isNotEmpty());
        auth("register", newEmail(), "ق".repeat(40)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_TOO_LONG"));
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

    // ---------- helpers ----------

    private static String newEmail() {
        return UUID.randomUUID() + "@test.example";
    }

    private ResultActions auth(String action, String email, String password) throws Exception {
        return mvc.perform(post("/auth/" + action).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)));
    }

    private String register(String email) throws Exception {
        String body = auth("register", email, PASSWORD).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private ResultActions topUp(String token, long amount) throws Exception {
        return mvc.perform(as(token, post("/wallets/me/top-up")).header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + "}"));
    }

    private ResultActions send(String token, String toEmail, String amount) throws Exception {
        return mvc.perform(as(token, post("/transfers")).header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"toEmail\":\"%s\",\"amount\":%s}".formatted(toEmail, amount)));
    }

    private static MockHttpServletRequestBuilder as(String token, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + token);
    }
}
