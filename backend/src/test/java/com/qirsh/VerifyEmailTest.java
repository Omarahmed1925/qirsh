package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

/** An account exists only for someone who can open its inbox. */
@IntegrationTest
class VerifyEmailTest extends ApiTestSupport {

    private static final String NEW_PASSWORD = "battery staple";

    @Autowired PasswordEncoder passwords;
    @Autowired JwtEncoder jwt;

    @AfterEach
    void mailWorksAgainAndBooksBalance() {
        mail.keepEmails();
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
    }

    /** 1 */
    @Test
    void registeringOnlySendsAnEmail() throws Exception {
        String email = newEmail();
        long users = count("users"), wallets = count("wallets");

        askForLink(email.toUpperCase()).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.accessToken").doesNotExist());

        assertThat(mail.sentTo(email)).singleElement().satisfies(e -> assertThat(e.token()).isNotNull());
        assertThat(count("users")).isEqualTo(users);
        assertThat(count("wallets")).isEqualTo(wallets);
    }

    /** 2 */
    @Test
    void usingTheLinkOpensOneWalletAndLogsIn() throws Exception {
        String email = newEmail();
        String login = accessToken(verify(linkFor(email), PASSWORD).andExpect(status().isOk()));

        mvc.perform(as(login, get("/wallets/me"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.balance").value(0));
        assertThat(accountsOf(email)).isEqualTo(1);
        assertThat(walletsOf(email)).isEqualTo(1);

        String later = accessToken(login(email, PASSWORD).andExpect(status().isOk()));
        mvc.perform(as(later, get("/wallets/me"))).andExpect(status().isOk());
    }

    /** 3 */
    @Test
    void checkingALinkNamesItsAddressAndChangesNothing() throws Exception {
        String email = newEmail();
        String link = linkFor(email);
        for (int i = 0; i < 2; i++) {
            check(link).andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email))
                    .andExpect(jsonPath("$.hasWallet").value(false))
                    .andExpect(jsonPath("$.accessToken").doesNotExist());
        }
        assertThat(accountsOf(email)).isZero();
        verify(link, PASSWORD).andExpect(status().isOk());
    }

    /** 4 */
    @Test
    void anUnverifiedAddressCantReceiveMoney() throws Exception {
        String alice = register(newEmail());
        topUp(alice, 1_000);
        String waiting = newEmail(), old = newEmail();
        linkFor(waiting);
        existingAccount(old, 0);

        for (String email : List.of(waiting, old)) {
            send(alice, email, "100").andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("RECIPIENT_NOT_FOUND"));
        }

        mvc.perform(as(alice, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(1_000));
        assertThat(balanceOf(old)).isZero();
    }

    /** 5 */
    @Test
    void anUnverifiedAccountCantLogIn() throws Exception {
        String email = newEmail();
        existingAccount(email, 0);

        login(email, PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_VERIFIED"));

        String wrong = login(email, "wrong password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS")).andReturn().getResponse().getContentAsString();
        String unknown = login(newEmail(), PASSWORD).andReturn().getResponse().getContentAsString();
        assertThat(wrong).isEqualTo(unknown);
    }

    /** 6 */
    @Test
    void anExistingAccountKeepsItsMoneyAndGetsANewPassword() throws Exception {
        String email = newEmail();
        String verifiedBefore = existingAccount(email, 700);
        String fromOldVersion = tokenFromBeforeThisFeature(email);
        assertRefused(verifiedBefore);
        assertRefused(fromOldVersion);

        String login = accessToken(verify(linkFor(email), NEW_PASSWORD).andExpect(status().isOk()));

        mvc.perform(as(login, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(700));
        mvc.perform(as(login, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(1)));
        assertThat(accountsOf(email)).isEqualTo(1);
        assertThat(walletsOf(email)).isEqualTo(1);
        login(email, NEW_PASSWORD).andExpect(status().isOk());
        login(email, PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
        // Tokens from before are refused even though they were made in the same second.
        assertRefused(verifiedBefore);
        assertRefused(fromOldVersion);
        assertRefused(tokenFromBeforeThisFeature(email));
    }

    /** 7 */
    @Test
    void aSuspendedAccountStaysSuspended() throws Exception {
        String email = newEmail();
        existingAccount(email, 0);
        db.update("update users set status = 'SUSPENDED' where email = ?", email);

        verify(linkFor(email), NEW_PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"))
                .andExpect(jsonPath("$.accessToken").doesNotExist());

        assertThat(db.queryForObject("select status from users where email = ?", String.class, email))
                .isEqualTo("SUSPENDED");
        login(email, NEW_PASSWORD).andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
    }

    /** 8 */
    @Test
    void registeringAgainGivesNothingAwayAndChangesNothing() throws Exception {
        String known = newEmail(), unknown = newEmail();
        register(known);
        letTimePass(known, Duration.ofMinutes(2));
        Map<String, Object> before = account(known);

        var toKnown = askForLink(known).andExpect(status().isAccepted()).andReturn().getResponse();
        var toUnknown = askForLink(unknown).andExpect(status().isAccepted()).andReturn().getResponse();

        assertThat(toKnown.getContentAsString().replace(known, unknown)).isEqualTo(toUnknown.getContentAsString());
        assertThat(toKnown.getHeaderNames()).isEqualTo(toUnknown.getHeaderNames());
        var email = mail.sentTo(known).getLast();
        assertThat(email.text()).contains("You already have a wallet.", "/#verify=" + email.token());
        assertThat(account(known)).isEqualTo(before);
    }

    @Test
    void someoneWhoForgotTheirPasswordChoosesANewOne() throws Exception {
        String email = newEmail();
        String oldLogin = register(email);
        topUp(oldLogin, 700).andExpect(status().isCreated());
        letTimePass(email, Duration.ofMinutes(2));

        String link = linkFor(email);
        check(link).andExpect(status().isOk()).andExpect(jsonPath("$.hasWallet").value(true));
        // Asking for a link, and looking at it, changes nothing.
        login(email, PASSWORD).andExpect(status().isOk());
        mvc.perform(as(oldLogin, get("/wallets/me"))).andExpect(status().isOk());

        String login = accessToken(verify(link, NEW_PASSWORD).andExpect(status().isOk()));
        mvc.perform(as(login, get("/wallets/me"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(700));
        assertRefused(oldLogin); // Whoever knew the old password is out.
        login(email, PASSWORD).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
        login(email, NEW_PASSWORD).andExpect(status().isOk());
        assertThat(accountsOf(email)).isEqualTo(1);
        assertThat(walletsOf(email)).isEqualTo(1);
        assertLinkRefused(link, "LINK_USED");
    }

    @Test
    void aNewPasswordEndsAllEarlierLinksAndTheyExpireToo() throws Exception {
        String email = newEmail();
        register(email);
        letTimePass(email, Duration.ofMinutes(2));
        String first = linkFor(email);
        letTimePass(email, Duration.ofMinutes(2));
        // Everything sent is in the past now, and so is the moment the account was opened.
        db.update("update users set email_verified_at = email_verified_at - interval '10 minutes' where email = ?", email);
        String second = linkFor(email);
        verify(second, NEW_PASSWORD).andExpect(status().isOk());
        assertLinkRefused(first, "LINK_USED");

        letTimePass(email, Duration.ofMinutes(2));
        String late = linkFor(email);
        db.update("update users set email_verified_at = email_verified_at - interval '3 days' where email = ?", email);
        letTimePass(email, Duration.ofHours(24).plusSeconds(1));
        assertLinkRefused(late, "LINK_EXPIRED");
        login(email, NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void aNewPasswordDoesntEndASuspension() throws Exception {
        String email = newEmail();
        register(email);
        letTimePass(email, Duration.ofMinutes(2));
        String link = linkFor(email);
        db.update("update users set status = 'SUSPENDED' where email = ?", email);
        verify(link, NEW_PASSWORD).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
        login(email, NEW_PASSWORD).andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
    }

    /** 9 */
    @Test
    void refusesLinksThatAreExpiredUsedOrUnknown() throws Exception {
        String late = newEmail();
        String expired = linkFor(late);
        letTimePass(late, Duration.ofHours(24).plusSeconds(1));
        assertLinkRefused(expired, "LINK_EXPIRED");
        assertThat(accountsOf(late)).isZero();

        String email = newEmail();
        String first = linkFor(email);
        letTimePass(email, Duration.ofMinutes(2));
        String second = linkFor(email);
        verify(first, PASSWORD).andExpect(status().isOk());
        Map<String, Object> before = account(email);
        assertLinkRefused(first, "LINK_USED");
        assertLinkRefused(second, "LINK_USED");
        assertThat(account(email)).isEqualTo(before);

        long users = count("users");
        assertLinkRefused("0".repeat(64), "LINK_INVALID");
        assertLinkRefused(linkFor(newEmail()).substring(0, 40), "LINK_INVALID");
        assertLinkRefused("", "LINK_INVALID");
        mvc.perform(post("/auth/link").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value("LINK_INVALID"));
        assertThat(count("users")).isEqualTo(users);
    }

    @Test
    void aLinkWorksUntilItIsADayOld() throws Exception {
        String email = newEmail();
        String link = linkFor(email);
        letTimePass(email, Duration.ofHours(24).minusMinutes(1));
        check(link).andExpect(status().isOk());
        verify(link, PASSWORD).andExpect(status().isOk());
    }

    /** 10, and the same for two different links to one address. */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @Timeout(60)
    void usingLinksAtTheSameTimeOpensOneWallet(boolean sameLink) throws Exception {
        String email = newEmail();
        String first = linkFor(email);
        letTimePass(email, Duration.ofMinutes(2));
        String second = sameLink ? first : linkFor(email);

        var answers = atOnce(8, i -> verify(i % 2 == 0 ? first : second, PASSWORD));

        assertThat(answers).filteredOn(a -> a.startsWith("200")).hasSize(1);
        assertThat(answers).filteredOn(a -> a.equals("422 LINK_USED")).hasSize(7);
        assertThat(accountsOf(email)).isEqualTo(1);
        assertThat(walletsOf(email)).isEqualTo(1);
    }

    /** 11 */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    @Timeout(60)
    void limitsEmailsToOneAMinuteAndFiveADay(boolean hasAccount) throws Exception {
        String email = newEmail();
        if (hasAccount) {
            register(email);
            db.update("delete from sent_emails where email = ?", email);
        }
        int before = mail.sentTo(email).size();

        assertThat(atOnce(8, i -> askForLink(email)))
                .filteredOn(a -> a.equals("429 TOO_MANY_EMAILS")).hasSize(7);
        assertThat(mail.sentTo(email)).hasSize(before + 1);

        for (int i = 2; i <= 5; i++) {
            letTimePass(email, Duration.ofSeconds(61));
            askForLink(email).andExpect(status().isAccepted());
        }
        letTimePass(email, Duration.ofSeconds(61));
        askForLink(email.toUpperCase()).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_EMAILS"));
        assertThat(mail.sentTo(email)).hasSize(before + 5);

        letTimePass(email, Duration.ofHours(24));
        askForLink(email).andExpect(status().isAccepted());
    }

    /** The wait is the same whether or not the address has an account, and waiting that long always works. */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void saysToWaitAMinuteAndThenSendsAgain(boolean hasAccount) throws Exception {
        String email = newEmail();
        if (hasAccount) {
            register(email);
            db.update("delete from sent_emails where email = ?", email);
        }
        askForLink(email).andExpect(status().isAccepted());

        int seconds = assertHasToWait(email, "1 minute");
        assertThat(seconds).isBetween(1, 60);

        letTimePass(email, Duration.ofSeconds(seconds));
        askForLink(email).andExpect(status().isAccepted());
    }

    /** The daily limit is the longer wait here. */
    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void saysHowLongUntilTheOldestOfFiveEmailsIsADayOld(boolean hasAccount) throws Exception {
        String email = newEmail();
        if (hasAccount) {
            register(email);
            db.update("delete from sent_emails where email = ?", email);
        }
        askForLink(email).andExpect(status().isAccepted());
        for (int i = 2; i <= 5; i++) {
            letTimePass(email, Duration.ofSeconds(61));
            askForLink(email).andExpect(status().isAccepted());
        }
        // The oldest is 4 minutes and 4 seconds old. The last one is new, but its minute is the shorter wait.
        assertThat(assertHasToWait(email, "24 hours")).isBetween(86_400 - 244 - 60, 86_400 - 244);

        db.update("""
                update sent_emails set sent_at = now() - interval '23 hours 5 minutes'
                where id = (select min(id) from sent_emails where email = ?)""", email);
        int seconds = assertHasToWait(email, "55 minutes");
        assertThat(seconds).isBetween(55 * 60 - 60, 55 * 60);

        letTimePass(email, Duration.ofSeconds(seconds));
        askForLink(email).andExpect(status().isAccepted());
    }

    /** The other kinds of error: ours, Spring's, a failed validation, and a missing login. */
    @Test
    void otherErrorsDontSayHowLongToWait() throws Exception {
        for (ResultActions answer : List.of(login(newEmail(), PASSWORD), check("unknown"), askForLink("not an email"),
                mvc.perform(get("/auth/register")), mvc.perform(get("/wallets/me")))) {
            answer.andExpect(status().is4xxClientError()).andExpect(jsonPath("$.code").exists())
                    .andExpect(jsonPath("$.retryAfterSeconds").doesNotExist())
                    .andExpect(header().doesNotExist("Retry-After"));
        }
    }

    /** 12 */
    @Test
    void saysSoWhenTheMailServerRefuses() throws Exception {
        String email = newEmail();
        int closedPort;
        try (var socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        mail.sendThrough("127.0.0.1", closedPort);
        assertEmailNotSentButRetryWorks(email);
    }

    /** 12 */
    @Test
    @Timeout(30)
    void saysSoWhenTheMailServerDoesntAnswer() throws Exception {
        String email = newEmail();
        try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            mail.sendThrough("127.0.0.1", silent.getLocalPort());
            Instant start = Instant.now();
            assertEmailNotSentButRetryWorks(email);
            assertThat(Duration.between(start, Instant.now())).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(8));
        }
    }

    /** Whoever is between us and the mail server can hide its offer to encrypt. Then nothing may be sent. */
    @Test
    @Timeout(30)
    void sendsNothingToAMailServerWithoutEncryption() throws Exception {
        String email = newEmail();
        try (var server = new PlainMailServer()) {
            mail.sendThrough("127.0.0.1", server.port());
            assertEmailNotSentButRetryWorks(email);
            assertThat(server.received()).anyMatch(line -> line.startsWith("EHLO"))
                    .noneMatch(line -> line.startsWith("MAIL") || line.contains(email));
        }
    }

    /** Mail servers repeat the address, and sometimes the text, when they refuse an email. */
    @ParameterizedTest
    @CsvSource({ "RECIPIENT, 550", "TEXT, 554" })
    @Timeout(30)
    @ExtendWith(OutputCaptureExtension.class)
    void logsNeitherTheAddressNorTheTokenWhenSendingFails(PlainMailServer.Refuses refuses, String replyCode,
            CapturedOutput output) throws Exception {
        String email = newEmail();
        try (var server = new PlainMailServer(refuses)) {
            mail.sendUnencryptedThrough(server.port());
            askForLink(email).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("EMAIL_NOT_SENT"));
            assertThat(server.received()).anyMatch(line -> line.contains(email));
        }
        assertThat(output.getAll()).contains("An email wasn't sent", replyCode)
                .doesNotContain(email).doesNotContain("#verify");
    }

    /** The mail library might read these as another address than the one we store. In JSON. */
    @ParameterizedTest
    @ValueSource(strings = {
            "omar.g\u0131za@test.example",                    // a Turkish letter that looks like an i
            "omar\uFF20test.example",                         // a full-width @
            "omar@\u212Aairo.example",                        // the Kelvin sign, which becomes a normal k in lower case
            "\\\"victim@test.example\\\"@test.example",
            "one@test.example,two@test.example",
            "one@test.example two@test.example",
            "one@test.example\\r\\nBcc: two@test.example",
            "one@test.example\\n",
            "Omar <omar@test.example>",
            "omar(comment)@test.example",
            "omar@[127.0.0.1]" })
    void refusesAddressesThatArentPlain(String email) throws Exception {
        long rows = count("sent_emails"), emails = mail.count();
        askForLink(email).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.email").value(startsWith("Enter one plain email address")));
        assertThat(count("sent_emails")).isEqualTo(rows);
        assertThat(mail.count()).isEqualTo(emails);
    }

    @ParameterizedTest
    @ValueSource(strings = { "first.last+tag", "o'brien", "a_b-c", "1" })
    void acceptsOrdinaryAddresses(String name) throws Exception {
        askForLink(name + "." + newEmail()).andExpect(status().isAccepted());
    }

    /** 13 */
    @Test
    void theTokenIsOnlyInTheEmailAndTheLinkIgnoresTheHostHeader() throws Exception {
        String email = newEmail();
        mvc.perform(post("/auth/register").header("Host", "evil.example").header("X-Forwarded-Host", "evil.example")
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"%s\"}".formatted(email)))
                .andExpect(status().isAccepted());

        var sent = mail.sentTo(email).getLast();
        assertThat(sent.text()).contains("http://localhost:5173/#verify=" + sent.token()).doesNotContain("evil");
        assertThat(sent.token()).hasSize(64);   // 32 bytes in hex
        assertThat(db.queryForList("select * from sent_emails where email = ?", email).toString())
                .doesNotContain(sent.token());
    }

    /** 14 */
    @Test
    void aRefusedPasswordLeavesTheLinkWorking() throws Exception {
        String email = newEmail();
        String link = linkFor(email);
        verify(link, "short").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fields.password").isNotEmpty());
        verify(link, "ق".repeat(40)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_TOO_LONG"));
        assertThat(accountsOf(email)).isZero();
        verify(link, PASSWORD).andExpect(status().isOk());
    }

    // ---------- helpers ----------

    /** An account as it was before this feature: a wallet, maybe with money, but nobody checked the address. */
    private String existingAccount(String email, long balance) throws Exception {
        String token = register(email);
        if (balance > 0) {
            topUp(token, balance).andExpect(status().isCreated());
        }
        db.update("update users set email_verified_at = null where email = ?", email);
        db.update("delete from sent_emails where email = ?", email);
        return token;
    }

    private String tokenFromBeforeThisFeature(String email) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder()
                .subject(db.queryForObject("select id from users where email = ?", String.class, email))
                .claim("email", email).claim("role", "USER").issuedAt(now).expiresAt(now.plusSeconds(3600)).build();
        return jwt.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private void assertRefused(String login) throws Exception {
        mvc.perform(as(login, get("/wallets/me"))).andExpect(status().isUnauthorized());
        topUp(login, 100).andExpect(status().isUnauthorized());
    }

    private void assertLinkRefused(String link, String code) throws Exception {
        check(link).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value(code));
        verify(link, NEW_PASSWORD).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value(code));
    }

    private void assertEmailNotSentButRetryWorks(String email) throws Exception {
        askForLink(email).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("EMAIL_NOT_SENT"));
        mail.keepEmails();
        verify(linkFor(email), PASSWORD).andExpect(status().isOk());
    }

    /** Asks for a link and is told to wait. Returns the seconds the answer gives. */
    private int assertHasToWait(String email, String wait) throws Exception {
        var answer = askForLink(email).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_EMAILS"))
                .andExpect(jsonPath("$.detail").value(
                        "We already sent an email. Check your inbox and spam, or try again in " + wait + "."))
                .andReturn().getResponse();
        int seconds = JsonPath.read(answer.getContentAsString(), "$.retryAfterSeconds");
        assertThat(answer.getHeader("Retry-After")).isEqualTo(String.valueOf(seconds));
        return seconds;
    }

    /** Moves everything sent to this address into the past, as if time had passed. */
    private void letTimePass(String email, Duration time) {
        db.update("update sent_emails set sent_at = sent_at - make_interval(secs => ?) where email = ?",
                (double) time.toSeconds(), email);
    }

    private long count(String table) {
        return db.queryForObject("select count(*) from " + table, Long.class);
    }

    private long accountsOf(String email) {
        return db.queryForObject("select count(*) from users where email = ?", Long.class, email);
    }

    private long walletsOf(String email) {
        return db.queryForObject("select count(*) from wallets w join users u on u.id = w.user_id where u.email = ?",
                Long.class, email);
    }

    private long balanceOf(String email) {
        return db.queryForObject("select w.balance from wallets w join users u on u.id = w.user_id where u.email = ?",
                Long.class, email);
    }

    private Map<String, Object> account(String email) {
        return db.queryForMap("select * from users where email = ?", email);
    }

    private interface Call {
        ResultActions run(int index) throws Exception;
    }

    /** Sends n requests released together. Returns "200" or "422 LINK_USED" for each. */
    private static List<String> atOnce(int n, Call call) throws Exception {
        try (var pool = Executors.newFixedThreadPool(n)) {
            var start = new CyclicBarrier(n);
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int index = i;
                futures.add(pool.submit((Callable<String>) () -> {
                    start.await();
                    var response = call.run(index).andReturn().getResponse();
                    return response.getStatus() < 400 ? "" + response.getStatus() : response.getStatus() + " "
                            + JsonPath.read(response.getContentAsString(), "$.code");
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
