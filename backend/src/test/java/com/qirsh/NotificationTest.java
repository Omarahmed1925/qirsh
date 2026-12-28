package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.jayway.jsonpath.JsonPath;
import com.qirsh.service.HeldTransferUpkeep;
import com.qirsh.service.ScheduledPaymentService;

/** What people hear in the app about their wallet. */
@IntegrationTest
class NotificationTest extends ApiTestSupport {

    @Autowired ScheduledPaymentService planned;
    @Autowired HeldTransferUpkeep upkeep;

    String aliceEmail, bobEmail, alice, bob;

    @BeforeEach
    void people() throws Exception {
        aliceEmail = newEmail();
        bobEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(bobEmail);
        topUp(alice, 1_000_000).andExpect(status().isCreated());
    }

    @Test
    void whoeverGetsMoneyHearsOfItOnceAndTheSenderDoesNot() throws Exception {
        UUID key = UUID.randomUUID();
        send(alice, bobEmail, "5000", key).andExpect(status().isCreated());
        send(alice, bobEmail, "5000", key).andExpect(status().isCreated());
        newest(bob).andExpect(jsonPath("$.unread").value(1)).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].kind").value("RECEIVED")).andExpect(jsonPath("$.items[0].read").value(false))
                .andExpect(jsonPath("$.items[0].counterparty").value(aliceEmail)).andExpect(jsonPath("$.items[0].amount").value(5_000));
        assertThat(kinds(alice)).as("neither for paying nor for adding money").isEmpty();
    }

    @Test
    void aPaymentThatFailsTellsNobody() throws Exception {
        send(alice, bobEmail, "1000001").andExpect(status().isUnprocessableContent());
        assertThat(kinds(bob)).isEmpty();
    }

    @Test
    void readingMarksOnlyWhatWasSeenAndOnlyYourOwn() throws Exception {
        send(alice, bobEmail, "100").andExpect(status().isCreated());
        long seen = idOfNewest(bob);
        send(alice, bobEmail, "200").andExpect(status().isCreated());
        read(alice, seen + 1_000);
        newest(bob).andExpect(jsonPath("$.unread").value(2));
        read(bob, seen);
        read(bob, seen);
        newest(bob).andExpect(jsonPath("$.unread").value(1)).andExpect(jsonPath("$.items[0].read").value(false))
                .andExpect(jsonPath("$.items[1].read").value(true));
    }

    @Test
    void theListEndsAfterFiftyAndTheCountDoesNot() throws Exception {
        db.update("""
                insert into notifications (wallet_id, kind, other_wallet_id, amount)
                select (%s), 'RECEIVED', (%s), n from generate_series(1, 60) n
                """.formatted(WALLET_OF, WALLET_OF), bobEmail, aliceEmail);
        newest(bob).andExpect(jsonPath("$.items", hasSize(50))).andExpect(jsonPath("$.unread").value(60))
                .andExpect(jsonPath("$.items[0].amount").value(60));
    }

    @Test
    void aRequestTellsThePayerAndDecliningItTellsTheOtherOnce() throws Exception {
        long id = JsonPath.<Integer>read(json(post(bob, "/requests",
                "{\"fromEmail\":\"%s\",\"amount\":700}".formatted(aliceEmail)).andExpect(status().isCreated())), "$.id");
        newest(alice).andExpect(jsonPath("$.items[0].kind").value("REQUESTED"))
                .andExpect(jsonPath("$.items[0].counterparty").value(bobEmail));
        post(alice, "/requests/" + id + "/decline", "").andExpect(status().isOk());
        post(alice, "/requests/" + id + "/decline", "").andExpect(status().isOk());
        assertThat(kinds(bob)).containsExactly("REQUEST_DECLINED");
    }

    @Test
    void theSenderHearsWhatBecameOfAHeldPayment() throws Exception {
        String admin = registerAdmin(newEmail());
        post(admin, "/admin/held-transfers/" + held() + "/release", "").andExpect(status().isOk());
        assertThat(kinds(alice)).containsExactly("HELD_RELEASED");
        assertThat(kinds(bob)).containsExactly("RECEIVED");
        db.update("update transfers set created_at = created_at - interval '2 days'");
        db.update("delete from notifications");
        String carolEmail = newEmail();
        register(carolEmail);
        topUp(alice, 2_000_000).andExpect(status().isCreated());
        long id = idOf(send(alice, carolEmail, "600000"));
        post(admin, "/admin/held-transfers/" + id + "/decline", "").andExpect(status().isOk());
        idOf(send(alice, carolEmail, "610000"));
        db.update("update held_transfers set created_at = created_at - interval '8 days' where status = 'HELD'");
        upkeep.expireOld();
        upkeep.expireOld();
        assertThat(kinds(alice)).containsExactly("HELD_EXPIRED", "HELD_DECLINED");
    }

    @Test
    void aPlannedPaymentTellsWhatCameOfIt() throws Exception {
        for (long amount : new long[] { 100, 600_000, 9_000_000 }) {
            LocalDate tomorrow = LocalDate.now(ZoneId.of("Africa/Cairo")).plusDays(1);
            post(alice, "/scheduled-payments", "{\"toEmail\":\"%s\",\"amount\":%d,\"repeats\":\"ONCE\",\"firstOn\":\"%s\"}"
                    .formatted(bobEmail, amount, tomorrow)).andExpect(status().isCreated());
        }
        db.update("update scheduled_payments set starts_on = starts_on - 2, next_on = next_on - 2 where next_on is not null");
        planned.payDue();
        assertThat(kinds(alice)).containsExactly("PLANNED_MISSED", "PLANNED_HELD", "PLANNED_SENT");
    }

    @Test
    void aReversalTellsBothInWordsOfTheirOwn() throws Exception {
        long id = idOf(send(alice, bobEmail, "5000"));
        String admin = registerAdmin(newEmail());
        reverse(admin, id).andExpect(status().isCreated());
        assertThat(kinds(bob)).containsExactly("TAKEN_BACK", "RECEIVED");
        assertThat(kinds(alice)).containsExactly("CAME_BACK");
    }

    @Test
    void aFreezeIsHeardOfAndNamesNobody() throws Exception {
        String admin = registerAdmin(newEmail());
        long wallet = db.queryForObject(WALLET_OF, Long.class, bobEmail);
        for (String action : List.of("freeze", "unfreeze")) {
            post(admin, "/admin/wallets/" + wallet + "/" + action, "{\"reason\":\"Checking\"}").andExpect(status().isOk());
        }
        assertThat(kinds(bob)).containsExactly("UNFROZEN", "FROZEN");
        newest(bob).andExpect(jsonPath("$.items[0].counterparty").isEmpty()).andExpect(jsonPath("$.items[0].amount").isEmpty());
    }

    @Test
    void movingMoneyToYourOwnJarTellsYouNothing() throws Exception {
        long jar = idOf(post(alice, "/jars", "{\"name\":\"Trip\"}"));
        mvc.perform(as(alice, MockMvcRequestBuilders.post("/jars/" + jar + "/put-in"))
                .header("Idempotency-Key", UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content("{\"amount\":500}"))
                .andExpect(status().is2xxSuccessful());
        assertThat(kinds(alice)).isEmpty();
    }

    @Test
    void youHaveToBeLoggedIn() throws Exception {
        mvc.perform(get("/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(MockMvcRequestBuilders.post("/notifications/1/read")).andExpect(status().isUnauthorized());
    }

    // ---------- helpers ----------

    private static final String WALLET_OF = "select w.id from wallets w join users u on u.id = w.user_id where u.email = ?";

    private long held() throws Exception {
        return idOf(send(alice, bobEmail, "600000").andExpect(status().isAccepted()));
    }

    private ResultActions newest(String token) throws Exception {
        return mvc.perform(as(token, get("/notifications"))).andExpect(status().isOk());
    }

    /** Newest first. */
    private List<String> kinds(String token) throws Exception {
        return JsonPath.read(json(newest(token)), "$.items[*].kind");
    }

    private long idOfNewest(String token) throws Exception {
        return JsonPath.<Integer>read(json(newest(token)), "$.items[0].id");
    }

    private void read(String token, long upTo) throws Exception {
        post(token, "/notifications/" + upTo + "/read", "").andExpect(status().isNoContent());
    }

    private ResultActions post(String token, String path, String body) throws Exception {
        return mvc.perform(as(token, MockMvcRequestBuilders.post(path)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static long idOf(ResultActions answer) throws Exception {
        return JsonPath.<Integer>read(json(answer), "$.id");
    }

    private static String json(ResultActions answer) throws Exception {
        return answer.andReturn().getResponse().getContentAsString();
    }
}
