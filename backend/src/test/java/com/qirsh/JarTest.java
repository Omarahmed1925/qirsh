package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class JarTest extends ApiTestSupport {

    String aliceEmail, alice, bob;

    @BeforeEach
    void people() throws Exception {
        aliceEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(newEmail());
        topUp(alice, 100_000).andExpect(status().isCreated());
    }

    @AfterEach
    void theBooksBalance() {
        assertThat(db.queryForObject("select sum(balance) from wallets", Long.class)).isZero();
        assertThat(db.queryForObject("""
                select count(*) from wallets w where balance <> (select coalesce(sum(case direction when 'CREDIT'
                    then amount else -amount end), 0) from ledger_entries where wallet_id = w.id)
                """, Long.class)).isZero();
    }

    @Test
    void moneyGoesIntoAJarAndOutAgain() throws Exception {
        long jar = newJar(alice, "  Laptop ");
        move(alice, jar, "put-in", 14_000).andExpect(status().isOk()).andExpect(jsonPath("$.jars[0].name").value("Laptop"))
                .andExpect(jsonPath("$.jars[0].balance").value(14_000));
        expectBalance(86_000);
        move(alice, jar, "take-out", 4_000).andExpect(jsonPath("$.jars[0].balance").value(10_000));
        expectBalance(90_000);
        mvc.perform(as(alice, get("/transfers")))
                .andExpect(jsonPath("$.items[0].kind").value("FROM_JAR")).andExpect(jsonPath("$.items[0].jar").value("Laptop"))
                .andExpect(jsonPath("$.items[1].kind").value("TO_JAR")).andExpect(jsonPath("$.items[1].counterparty").isEmpty())
                .andExpect(jsonPath("$.items[2].kind").value("TOP_UP")).andExpect(jsonPath("$.items[2].jar").isEmpty());
    }

    @Test
    void aJarCanHaveAGoal() throws Exception {
        long jar = ((Number) read(mvc.perform(as(alice, post("/jars")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Trip\",\"goal\":500000}")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.goal").value(500_000)), "$.id")).longValue();
        newJar(alice, "Laptop");
        goal(alice, jar, "100").andExpect(status().isOk()).andExpect(jsonPath("$.items[0].goal").value(100))
                .andExpect(jsonPath("$.items[1].goal").isEmpty());
        // Reaching it, or passing it, stops nothing.
        move(alice, jar, "put-in", 5_000).andExpect(jsonPath("$.jars[0].goal").value(100));
        goal(alice, jar, "null").andExpect(jsonPath("$.items[0].goal").isEmpty()).andExpect(jsonPath("$.items[0].balance").value(5_000));
        for (String wrong : new String[] { "0", "-1", "100000001" }) {
            goal(alice, jar, wrong).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.goal").isNotEmpty());
        }
        refused(goal(bob, jar, "100"), 404, "JAR_NOT_FOUND");
        close(alice, jar);
        refused(goal(alice, jar, "100"), 404, "JAR_NOT_FOUND");
    }

    @Test
    void refusesMoreThanThereIs() throws Exception {
        long jar = newJar(alice, "Laptop");
        refused(move(alice, jar, "put-in", 100_001), 422, "INSUFFICIENT_BALANCE");
        move(alice, jar, "put-in", 5_000);
        refused(move(alice, jar, "take-out", 5_001), 422, "NOT_ENOUGH_IN_JAR");
        move(alice, jar, "put-in", 0).andExpect(status().isBadRequest());
        expectBalance(95_000);
    }

    @Test
    void theSameRequestTwiceMovesTheMoneyOnce() throws Exception {
        long jar = newJar(alice, "Laptop");
        for (String way : new String[] { "put-in", "take-out" }) {
            UUID key = UUID.randomUUID();
            Object first = read(move(alice, jar, way, 5_000, key), "$.transferId");
            assertThat(read(move(alice, jar, way, 5_000, key), "$.transferId")).isEqualTo(first);
            refused(move(alice, jar, way, 5_001, key), 409, "IDEMPOTENCY_KEY_REUSED");
        }
        expectBalance(100_000);
    }

    @Test
    void nobodyElseSeesOrTouchesAJar() throws Exception {
        long jar = newJar(alice, "Laptop");
        move(alice, jar, "put-in", 5_000);
        topUp(bob, 9_000);
        refused(move(bob, jar, "take-out", 5_000), 404, "JAR_NOT_FOUND");
        refused(move(bob, jar, "put-in", 5_000), 404, "JAR_NOT_FOUND");
        refused(close(bob, jar), 404, "JAR_NOT_FOUND");
        long alicesWallet = walletId(aliceEmail);
        refused(move(bob, alicesWallet, "take-out", 5_000), 404, "JAR_NOT_FOUND");
        mvc.perform(as(bob, get("/jars"))).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(get("/jars")).andExpect(status().isUnauthorized());
    }

    @Test
    void closingAJarGivesBackWhatIsLeft() throws Exception {
        long jar = newJar(alice, "Laptop");
        move(alice, jar, "put-in", 7_050);
        close(alice, jar).andExpect(status().isNoContent());
        close(alice, jar).andExpect(status().isNoContent());
        expectBalance(100_000);
        mvc.perform(as(alice, get("/jars"))).andExpect(jsonPath("$.items", hasSize(0)));
        refused(move(alice, jar, "put-in", 100), 404, "JAR_NOT_FOUND");
        newJar(alice, "Laptop"); // the name is free again
        mvc.perform(as(alice, get("/transfers"))).andExpect(jsonPath("$.items[0].jar").value("Laptop"));
    }

    @Test
    void namesAreCheckedAndThereAreTenJarsAtMost() throws Exception {
        newJar(alice, "Laptop");
        refused(create(alice, "laptop"), 409, "JAR_EXISTS");
        create(alice, " ").andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.name").value("Give the jar a name."));
        create(alice, "x".repeat(41)).andExpect(status().isBadRequest());
        create(alice, "🏖".repeat(40)).andExpect(status().isCreated());
        for (int i = 2; i < 10; i++) {
            newJar(alice, "Jar " + i);
        }
        refused(create(alice, "One more"), 422, "TOO_MANY_JARS");
        newJar(bob, "Laptop");
    }

    @Test
    void aFrozenWalletMovesNothing() throws Exception {
        long jar = newJar(alice, "Laptop");
        move(alice, jar, "put-in", 5_000);
        db.update("update wallets set status = 'FROZEN' where id = ?", walletId(aliceEmail));
        for (String way : new String[] { "put-in", "take-out" }) {
            refused(move(alice, jar, way, 1_000), 422, "WALLET_FROZEN");
        }
        refused(close(alice, jar), 422, "WALLET_FROZEN");
        refused(create(alice, "Another"), 422, "WALLET_FROZEN");
        mvc.perform(as(alice, get("/jars"))).andExpect(jsonPath("$.items[0].balance").value(5_000));
    }

    /** They are the person's own money, so they don't make a payment unusual or use up the most a person can send. */
    @Test
    void jarsDontCountAsPayments() throws Exception {
        String carolEmail = newEmail();
        register(carolEmail);
        topUp(alice, 10_000_000);
        long jar = newJar(alice, "House");
        move(alice, jar, "put-in", 9_000_000).andExpect(status().isOk());
        send(alice, carolEmail, "1000").andExpect(status().isCreated());
        mvc.perform(as(alice, get("/transfers/people"))).andExpect(jsonPath("$.emails", hasSize(0)));
    }

    @Test
    void adminsSeeThatItIsAJarAndCantReverseIt() throws Exception {
        String admin = registerAdmin(newEmail());
        long jar = newJar(alice, "Secret plan");
        long transfer = ((Number) read(move(alice, jar, "put-in", 5_000), "$.transferId")).longValue();
        refused(reverse(admin, transfer), 422, "OWN_JAR");
        String list = mvc.perform(as(admin, get("/admin/transfers").param("email", aliceEmail)))
                .andExpect(jsonPath("$.items[0].jar").value(true)).andExpect(jsonPath("$.items[0].from").value(aliceEmail))
                .andExpect(jsonPath("$.items[1].jar").value(false)).andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain("Secret plan");
    }

    /** Otherwise a thief could put the money in a jar, where it could never be taken back. */
    @Test
    void aReversalAlsoTakesTheMoneyOutOfJars() throws Exception {
        String admin = registerAdmin(newEmail()), thiefEmail = newEmail();
        String thief = register(thiefEmail);
        long stolen = ((Number) read(send(alice, thiefEmail, "10000"), "$.id")).longValue();
        long more = ((Number) read(send(alice, thiefEmail, "5000"), "$.id")).longValue();
        long one = newJar(thief, "One"), two = newJar(thief, "Two");
        move(thief, one, "put-in", 6_000);
        move(thief, two, "put-in", 8_000);
        db.update("update wallets set status = 'FROZEN' where id = ?", walletId(thiefEmail));
        reverse(admin, stolen).andExpect(status().isCreated());
        expectBalance(95_000);
        mvc.perform(as(thief, get("/jars"))).andExpect(jsonPath("$.items[0].balance").value(0))
                .andExpect(jsonPath("$.items[1].balance").value(5_000));
        reverse(admin, more).andExpect(status().isCreated());
        expectBalance(100_000);
    }

    @Test
    void aReversalThatCantTakeEverythingTakesNothing() throws Exception {
        String admin = registerAdmin(newEmail()), thiefEmail = newEmail(), carolEmail = newEmail();
        String thief = register(thiefEmail);
        register(carolEmail);
        long stolen = ((Number) read(send(alice, thiefEmail, "10000"), "$.id")).longValue();
        long jar = newJar(thief, "One");
        move(thief, jar, "put-in", 6_000);
        send(thief, carolEmail, "1000");
        refused(reverse(admin, stolen), 422, "INSUFFICIENT_BALANCE");
        mvc.perform(as(thief, get("/jars"))).andExpect(jsonPath("$.items[0].balance").value(6_000));
        mvc.perform(as(thief, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(3_000));
    }

    @Test
    void statementsSayThatItWentToAJar() throws Exception {
        long jar = newJar(alice, "إجازة 🏖");
        move(alice, jar, "put-in", 5_000);
        move(alice, jar, "take-out", 2_000);
        String month = read(mvc.perform(as(alice, get("/statements"))), "$.months[0]").toString();
        assertThat(mvc.perform(as(alice, get("/statements/" + month).param("format", "csv"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("To a savings jar", "From a savings jar");
        mvc.perform(as(alice, get("/statements/" + month).param("format", "pdf"))).andExpect(status().isOk());
    }

    /** Money that goes in while the jar is being closed must not get stuck in it. */
    @Test
    void noMoneyIsLeftInAJarThatClosesMeanwhile() throws Exception {
        for (int round = 0; round < 5; round++) {
            long jar = newJar(alice, "Round " + round);
            move(alice, jar, "put-in", 1_000);
            try (var threads = Executors.newFixedThreadPool(4)) {
                Callable<Integer> put = () -> move(alice, jar, "put-in", 500).andReturn().getResponse().getStatus();
                Callable<Integer> close = () -> close(alice, jar).andReturn().getResponse().getStatus();
                for (var answer : threads.invokeAll(List.of(put, close, put, close))) {
                    assertThat(answer.get()).isIn(200, 204, 404);
                }
            }
            assertThat(db.queryForObject("select balance from wallets where id = ?", Long.class, jar)).isZero();
        }
        expectBalance(100_000);
    }

    private long newJar(String token, String name) throws Exception {
        return ((Number) read(create(token, name).andExpect(status().isCreated()), "$.id")).longValue();
    }

    private ResultActions create(String token, String name) throws Exception {
        return mvc.perform(as(token, post("/jars")).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"));
    }

    private ResultActions move(String token, long jar, String way, long amount) throws Exception {
        return move(token, jar, way, amount, UUID.randomUUID());
    }

    private ResultActions move(String token, long jar, String way, long amount, UUID key) throws Exception {
        return mvc.perform(as(token, post("/jars/" + jar + "/" + way)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":" + amount + "}"));
    }

    private ResultActions goal(String token, long jar, String goal) throws Exception {
        return mvc.perform(as(token, put("/jars/" + jar + "/goal")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"goal\":" + goal + "}"));
    }

    private ResultActions close(String token, long jar) throws Exception {
        return mvc.perform(as(token, post("/jars/" + jar + "/close")));
    }

    private void expectBalance(long balance) throws Exception {
        mvc.perform(as(alice, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(balance));
    }

    private long walletId(String email) {
        return db.queryForObject("select w.id from wallets w join users u on u.id = w.user_id where email = ?", Long.class, email);
    }

    private static void refused(ResultActions answer, int status, String code) throws Exception {
        answer.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    private static Object read(ResultActions answer, String path) throws Exception {
        return JsonPath.read(answer.andReturn().getResponse().getContentAsString(), path);
    }
}
