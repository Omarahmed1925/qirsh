package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.qirsh.service.LoginService;
import com.qirsh.util.Totp;

/** Two-step login, and the list of places where someone is logged in. */
@IntegrationTest
class TwoStepLoginTest extends ApiTestSupport {

    private static final String FIREFOX = "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0";

    @Autowired LoginService logins;

    String email, alice;
    byte[] secret;

    @BeforeEach
    void person() throws Exception {
        email = newEmail();
        alice = register(email);
    }

    // ---------- two-step login ----------

    @Test
    void aLoginTakesACodeOnceItIsOnAndEachCodeWorksOnce() throws Exception {
        start(PASSWORD).andExpect(status().isOk());
        login(email, PASSWORD).andExpect(status().isOk()); // not confirmed yet
        turnOn();
        refused(login(email, PASSWORD), "CODE_NEEDED");
        refused(login("123456x"), "CODE_WRONG");
        refused(login(codeAt(0)), "CODE_WRONG"); // it turned this on
        String next = codeAt(1);
        login(" " + next.substring(0, 3) + " " + next.substring(3)).andExpect(status().isOk());
        refused(login(next), "CODE_WRONG");
        assertThat(notices()).singleElement().asString().contains("password and a code");
    }

    @Test
    void aWrongPasswordNeverSaysThatACodeIsNeeded() throws Exception {
        turnOn();
        login(email, "not the password").andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
    }

    @Test
    void ofManyLoginsWithOneCodeOneGetsIn() throws Exception {
        turnOn();
        String code = codeAt(1);
        Callable<Integer> login = () -> login(code).andReturn().getResponse().getStatus();
        int in = 0;
        try (var threads = Executors.newFixedThreadPool(4)) {
            for (var answer : threads.invokeAll(Collections.nCopies(4, login))) {
                in += answer.get() == 200 ? 1 : 0;
            }
        }
        assertThat(in).isEqualTo(1);
    }

    @Test
    void afterFiveWrongCodesTheRightOneWaitsAndTheOwnerHearsOnce() throws Exception {
        turnOn();
        for (int i = 0; i < 5; i++) {
            refused(login("wrong"), "CODE_WRONG");
        }
        for (int i = 0; i < 2; i++) {
            login(codeAt(1)).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("TOO_MANY_CODES"));
        }
        assertThat(notices()).filteredOn(text -> text.contains("5 wrong login codes")).hasSize(1);
        // The owner can still use the page for it, because that has a count of its own.
        stop(PASSWORD, codeAt(1)).andExpect(status().isNoContent());
        login(email, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aRecoveryCodeWorksOnceAndNewOnesReplaceTheOldOnes() throws Exception {
        List<String> codes = turnOn();
        assertThat(codes).hasSize(10).doesNotHaveDuplicates().allMatch(code -> code.matches("[a-z2-9]{5}-[a-z2-9]{5}"));
        login(codes.get(0).toUpperCase()).andExpect(status().isOk());
        refused(login(codes.get(0)), "CODE_WRONG");
        overview(alice).andExpect(jsonPath("$.recoveryCodesLeft").value(9));
        List<String> next = JsonPath.read(json(call("/security/two-step/recovery-codes",
                body(PASSWORD, codes.get(1))).andExpect(status().isOk())), "$.recoveryCodes");
        refused(login(codes.get(2)), "CODE_WRONG");
        login(next.get(0)).andExpect(status().isOk());
        assertThat(db.queryForList("select code_hash from recovery_codes", String.class)).doesNotContainAnyElementsOf(next);
    }

    @Test
    void someoneElsesRecoveryCodeDoesNotWork() throws Exception {
        String theirs = turnOn().getFirst();
        email = newEmail();
        alice = register(email);
        turnOn();
        refused(login(theirs), "CODE_WRONG");
    }

    @Test
    void changingItTakesThePasswordAndACode() throws Exception {
        refused(start("not the password"), "PASSWORD_WRONG");
        turnOn();
        refused(stop("not the password", codeAt(1)), "PASSWORD_WRONG");
        refused(stop(PASSWORD, "000000x"), "CODE_WRONG");
        start(PASSWORD).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("TWO_STEP_ON"));
        call("/security/two-step/confirm", "{\"code\":\"" + codeAt(1) + "\"}").andExpect(status().isConflict());
        overview(alice).andExpect(jsonPath("$.twoStep").value(true));
        stop(PASSWORD, codeAt(1)).andExpect(status().isNoContent());
        overview(alice).andExpect(jsonPath("$.twoStep").value(false)).andExpect(jsonPath("$.recoveryCodesLeft").value(0));
        assertThat(notices().getLast()).contains("takes only your password");
    }

    @Test
    void startingAgainMakesTheFirstSecretUseless() throws Exception {
        start(PASSWORD);
        String old = codeAt(0);
        start(PASSWORD);
        refused(call("/security/two-step/confirm", "{\"code\":\"" + old + "\"}"), "CODE_WRONG");
        overview(alice).andExpect(jsonPath("$.twoStep").value(false));
    }

    @Test
    void theSecretIsNotReadableInTheDatabase() throws Exception {
        start(PASSWORD).andExpect(jsonPath("$.link").value("otpauth://totp/Qirsh:" + email.replace("@", "%40") + "?secret="
                + Totp.base32(secret) + "&issuer=Qirsh"));
        byte[] stored = db.queryForObject("select t.secret from two_step t join users u on u.id = t.user_id where u.email = ?",
                byte[].class, email);
        assertThat(java.util.HexFormat.of().formatHex(stored)).doesNotContain(java.util.HexFormat.of().formatHex(secret));
    }

    // ---------- a new password by email ----------

    @Test
    void inTheFirstDaysTheOwnerOfTheInboxCanTurnItOffWithANewPassword() throws Exception {
        turnOn();
        db.update("update sent_emails set sent_at = sent_at - interval '2 minutes'");
        String link = linkFor(email);
        check(link).andExpect(jsonPath("$.needsCode").value(false));
        verify(link, "battery staple").andExpect(status().isOk());
        login(email, "battery staple").andExpect(status().isOk());
        assertThat(notices().getLast()).contains("takes only your password");
    }

    @Test
    void afterThatANewPasswordTakesACodeToo() throws Exception {
        turnOn();
        db.update("update two_step set confirmed_at = confirmed_at - interval '4 days'");
        db.update("update sent_emails set sent_at = sent_at - interval '2 minutes'");
        String link = linkFor(email);
        check(link).andExpect(jsonPath("$.needsCode").value(true));
        refused(verify(link, "battery staple"), "CODE_NEEDED");
        refused(verify(link, "battery staple", "wrong"), "CODE_WRONG");
        mvc.perform(as(alice, get("/wallets/me"))).andExpect(status().isOk());
        verify(link, "battery staple", codeAt(1)).andExpect(status().isOk());
        refused(login(email, "battery staple"), "CODE_NEEDED");
    }

    // ---------- logins ----------

    @Test
    void theListNamesTheDevicesAndEndingOneStopsItAtOnce() throws Exception {
        String other = accessToken(mvc.perform(post("/auth/login").header("User-Agent", FIREFOX)
                .contentType(MediaType.APPLICATION_JSON).content(body(PASSWORD, null).replace("{", "{\"email\":\"" + email + "\",")))
                .andExpect(status().isOk()));
        String list = json(overview(alice).andExpect(jsonPath("$.logins", hasSize(2)))
                .andExpect(jsonPath("$.logins[0].device").value("Firefox on Linux")).andExpect(jsonPath("$.logins[0].current").value(false))
                .andExpect(jsonPath("$.logins[1].device").value("Unknown device")).andExpect(jsonPath("$.logins[1].current").value(true)));
        String id = JsonPath.read(list, "$.logins[0].id");

        String stranger = register(newEmail());
        mvc.perform(as(stranger, post("/security/logins/" + id + "/end"))).andExpect(status().isNoContent());
        mvc.perform(as(other, get("/wallets/me"))).andExpect(status().isOk());

        call("/security/logins/" + id + "/end", "").andExpect(status().isNoContent());
        call("/security/logins/" + id + "/end", "").andExpect(status().isNoContent());
        mvc.perform(as(other, get("/wallets/me"))).andExpect(status().isUnauthorized());
        topUp(other, 100).andExpect(status().isUnauthorized());
        overview(alice).andExpect(jsonPath("$.logins", hasSize(1)));
    }

    @Test
    void allOthersCanBeEndedAtOnceAndAlsoYourOwn() throws Exception {
        String second = accessToken(login(email, PASSWORD)), third = accessToken(login(email, PASSWORD));
        call("/security/logins/end-others", "").andExpect(status().isNoContent());
        for (String ended : List.of(second, third)) {
            mvc.perform(as(ended, get("/wallets/me"))).andExpect(status().isUnauthorized());
        }
        String own = JsonPath.read(json(overview(alice)), "$.logins[0].id");
        call("/security/logins/" + own + "/end", "").andExpect(status().isNoContent());
        mvc.perform(as(alice, get("/wallets/me"))).andExpect(status().isUnauthorized());
    }

    @Test
    void loginsThatRanOutLeaveTheListAndLaterTheDatabase() throws Exception {
        login(email, PASSWORD).andExpect(status().isOk());
        db.update("update logins set expires_at = now() - interval '2 days' where user_id = (select id from users where email = ?) "
                + "and id <> (?::uuid)", email, JsonPath.<String>read(json(overview(alice)), "$.logins[1].id"));
        overview(alice).andExpect(jsonPath("$.logins", hasSize(1)));
        logins.forgetOld();
        assertThat(db.queryForObject("select count(*) from logins l join users u on u.id = l.user_id where u.email = ?",
                Long.class, email)).isEqualTo(1);
        mvc.perform(as(alice, get("/wallets/me"))).andExpect(status().isOk());
    }

    // ---------- helpers ----------

    private List<String> turnOn() throws Exception {
        start(PASSWORD).andExpect(status().isOk());
        return JsonPath.read(json(call("/security/two-step/confirm", "{\"code\":\"" + codeAt(0) + "\"}").andExpect(status().isOk())),
                "$.recoveryCodes");
    }

    private ResultActions start(String password) throws Exception {
        ResultActions answer = call("/security/two-step/start", "{\"password\":\"" + password + "\"}");
        if (answer.andReturn().getResponse().getStatus() == 200) {
            secret = fromBase32(JsonPath.read(json(answer), "$.secret"));
        }
        return answer;
    }

    private ResultActions stop(String password, String code) throws Exception {
        return call("/security/two-step/stop", body(password, code));
    }

    private ResultActions login(String code) throws Exception {
        return auth("login", body(PASSWORD, code).replace("{", "{\"email\":\"" + email + "\","), "127.0.0.1");
    }

    private ResultActions verify(String link, String password, String code) throws Exception {
        return auth("verify", body(password, code).replace("{", "{\"token\":\"" + link + "\","), "127.0.0.1");
    }

    private static String body(String password, String code) {
        return "{\"password\":\"%s\",\"code\":%s}".formatted(password, code == null ? "null" : "\"" + code + "\"");
    }

    /** What the person's app shows now, or this many steps of 30 seconds later. */
    private String codeAt(int later) {
        return Totp.code(secret, Totp.stepAt(Instant.now()) + later);
    }

    private ResultActions overview(String token) throws Exception {
        return mvc.perform(as(token, get("/security"))).andExpect(status().isOk());
    }

    private ResultActions call(String path, String body) throws Exception {
        return mvc.perform(as(alice, post(path)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<String> notices() {
        return db.queryForList("select text from notices where email = ? order by id", String.class, email);
    }

    private static void refused(ResultActions answer, String code) throws Exception {
        answer.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value(code));
    }

    private static String json(ResultActions answer) throws Exception {
        return answer.andReturn().getResponse().getContentAsString();
    }

    private static byte[] fromBase32(String text) {
        var bits = new StringBuilder();
        for (char c : text.toCharArray()) {
            String five = Integer.toBinaryString("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c));
            bits.append("0".repeat(5 - five.length())).append(five);
        }
        byte[] bytes = new byte[bits.length() / 8];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(bits.substring(i * 8, i * 8 + 8), 2);
        }
        return bytes;
    }
}
