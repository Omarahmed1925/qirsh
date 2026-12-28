package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class PaymentRequestTest extends ApiTestSupport {

    String aliceEmail, bobEmail, alice, bob;

    /** Alice asks and Bob pays. */
    @BeforeEach
    void people() throws Exception {
        aliceEmail = newEmail();
        bobEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(bobEmail);
        topUp(bob, 2_000_000).andExpect(status().isCreated());
    }

    @Test
    void aRequestIsAskedAndPaid() throws Exception {
        long id = ask(5_000, "Dinner 🍲");
        mvc.perform(as(bob, get("/requests"))).andExpect(jsonPath("$.asked", hasSize(0)))
                .andExpect(jsonPath("$.toPay[0].counterparty").value(aliceEmail)).andExpect(jsonPath("$.toPay[0].amount").value(5_000))
                .andExpect(jsonPath("$.toPay[0].note").value("Dinner 🍲")).andExpect(jsonPath("$.toPay[0].status").value("PENDING"));
        act(bob, id, "pay").andExpect(status().isCreated()).andExpect(jsonPath("$.kind").value("SENT"))
                .andExpect(jsonPath("$.counterparty").value(aliceEmail)).andExpect(jsonPath("$.note").value("Dinner 🍲"));
        expectState(id, "PAID");
        expectBalance(alice, 5_000);
    }

    @Test
    void thePayerGetsAnEmailWithoutTheNote() throws Exception {
        ask(5_000, "Click evil.example");
        String text = db.queryForObject("select text from notices where email = ? order by id desc limit 1", String.class, bobEmail);
        assertThat(text).contains(aliceEmail, "50.00 EGP").doesNotContain("evil");
    }

    @Test
    void payingTwiceMovesTheMoneyOnce() throws Exception {
        long id = ask(5_000, null);
        Callable<Object> pay = () -> read(act(bob, id, "pay").andExpect(status().isCreated()), "$.id");
        Object first = null;
        try (var threads = Executors.newFixedThreadPool(6)) {
            for (var answer : threads.invokeAll(Collections.nCopies(6, pay))) {
                first = first == null ? answer.get() : first;
                assertThat(answer.get()).isEqualTo(first);
            }
        }
        expectBalance(alice, 5_000);
    }

    @Test
    void onlyThePayerPaysOrDeclinesAndOnlyTheOtherCancels() throws Exception {
        long id = ask(5_000, null);
        String carol = register(newEmail());
        for (String who : new String[] { alice, carol }) {
            refused(act(who, id, "pay"), 404, "REQUEST_NOT_FOUND");
            refused(act(who, id, "decline"), 404, "REQUEST_NOT_FOUND");
        }
        refused(act(bob, id, "cancel"), 404, "REQUEST_NOT_FOUND");
        refused(act(carol, id, "cancel"), 404, "REQUEST_NOT_FOUND");
        mvc.perform(post("/requests/" + id + "/pay")).andExpect(status().isUnauthorized());
        expectState(id, "PENDING");
    }

    @Test
    void anEndedRequestCantBePaid() throws Exception {
        long declined = ask(5_000, null);
        act(bob, declined, "decline").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DECLINED"));
        act(bob, declined, "decline").andExpect(status().isOk());
        refused(act(bob, declined, "pay"), 409, "REQUEST_ENDED");
        refused(act(alice, declined, "cancel"), 409, "REQUEST_ENDED");

        long cancelled = ask(5_000, null);
        act(alice, cancelled, "cancel").andExpect(jsonPath("$.status").value("CANCELLED"));
        refused(act(bob, cancelled, "pay"), 409, "REQUEST_ENDED");

        long paid = ask(5_000, null);
        act(bob, paid, "pay");
        refused(act(bob, paid, "decline"), 409, "REQUEST_ENDED");
        expectBalance(alice, 5_000);

        long old = ask(5_000, null);
        db.update("update payment_requests set created_at = now() - interval '31 days' where id = ?", old);
        refused(act(bob, old, "pay"), 409, "REQUEST_ENDED");
        mvc.perform(as(bob, get("/requests"))).andExpect(jsonPath("$.toPay[?(@.id == " + old + ")]").isEmpty());
    }

    @Test
    void theSameRequestAgainIsTheOneThatIsOpen() throws Exception {
        long id = ask(5_000, "Dinner");
        assertThat(ask(5_000, "Dinner")).isEqualTo(id);
        assertThat(db.queryForObject("select count(*) from notices where email = ?", Long.class, bobEmail)).isLessThanOrEqualTo(1);
        assertThat(ask(5_000, "Lunch")).isNotEqualTo(id);
        ask(6_000, null);
        refused(tryToAsk(alice, bobEmail, 7_000, null), 422, "TOO_MANY_OPEN");
        act(bob, id, "decline");
        assertThat(ask(5_000, "Dinner")).isNotEqualTo(id);
    }

    @Test
    void nobodyAsksMoreThan20TimesADay() throws Exception {
        for (int person = 0; person < 4; person++) {
            String email = newEmail();
            register(email);
            for (int i = 0; i < 5; i++) {
                act(alice, heldBy(tryToAsk(alice, email, 1_000, null).andExpect(status().isCreated())), "cancel");
            }
            refused(tryToAsk(alice, email, 1_000, null), 422, "TOO_MANY_OPEN");
        }
        refused(tryToAsk(alice, bobEmail, 5_000, null).andExpect(header().exists("Retry-After")), 429, "TOO_MANY_REQUESTS");
        db.update("update payment_requests set created_at = now() - interval '25 hours' where requester_wallet_id = "
                + "(select w.id from wallets w join users u on u.id = w.user_id where email = ?)", aliceEmail);
        ask(5_000, null);
    }

    @Test
    void refusesWhatCantBeAsked() throws Exception {
        refused(tryToAsk(alice, aliceEmail, 100, null), 422, "SAME_WALLET");
        refused(tryToAsk(alice, newEmail(), 100, null), 404, "RECIPIENT_NOT_FOUND");
        tryToAsk(alice, bobEmail, 0, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.amount").exists());
        tryToAsk(alice, bobEmail, 100, "x".repeat(141)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.note").exists());
        tryToAsk(alice, " ", 100, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.fromEmail").exists());
        freeze(aliceEmail);
        refused(tryToAsk(alice, bobEmail, 100, null), 422, "WALLET_FROZEN");
    }

    @Test
    void aPaymentThatCantBeMadeLeavesTheRequestOpen() throws Exception {
        long id = ask(3_000_000, null);
        refused(act(bob, id, "pay"), 422, "INSUFFICIENT_BALANCE");
        expectState(id, "PENDING");
        freeze(bobEmail);
        refused(act(bob, id, "pay"), 422, "WALLET_FROZEN");
        act(bob, id, "decline").andExpect(status().isOk());
    }

    @Test
    void anUnusualPaymentWaitsAndItsReleasePaysTheRequest() throws Exception {
        String admin = registerAdmin(newEmail());
        long id = ask(600_000, "A car");
        long held = heldBy(act(bob, id, "pay").andExpect(status().isAccepted()).andExpect(jsonPath("$.counterparty").value(aliceEmail)));
        assertThat(heldBy(act(bob, id, "pay").andExpect(status().isAccepted()))).isEqualTo(held);
        expectState(id, "CHECKING");
        refused(act(bob, id, "decline"), 409, "BEING_CHECKED");
        refused(act(alice, id, "cancel"), 409, "BEING_CHECKED");
        mvc.perform(as(admin, post("/admin/held-transfers/" + held + "/release"))).andExpect(status().isOk());
        expectState(id, "PAID");
        act(bob, id, "pay").andExpect(status().isCreated());
        expectBalance(alice, 600_000);
    }

    @Test
    void aRequestCanBePaidAgainWhenItsPaymentWasStopped() throws Exception {
        long id = ask(600_000, null);
        long first = heldBy(act(bob, id, "pay"));
        mvc.perform(as(bob, post("/transfers/held/" + first + "/cancel"))).andExpect(status().isOk());
        expectState(id, "PENDING");
        assertThat(heldBy(act(bob, id, "pay").andExpect(status().isAccepted()))).isNotEqualTo(first);
        expectBalance(alice, 0);
    }

    private long ask(long amount, String note) throws Exception {
        return heldBy(tryToAsk(alice, bobEmail, amount, note).andExpect(status().isCreated()));
    }

    private ResultActions tryToAsk(String who, String from, long amount, String note) throws Exception {
        return mvc.perform(as(who, post("/requests")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromEmail\":\"%s\",\"amount\":%d,\"note\":%s}".formatted(from, amount, note == null ? null : '"' + note + '"')));
    }

    private ResultActions act(String who, long id, String what) throws Exception {
        return mvc.perform(as(who, post("/requests/" + id + "/" + what)));
    }

    private void expectState(long id, String state) throws Exception {
        mvc.perform(as(alice, get("/requests"))).andExpect(jsonPath("$.asked[?(@.id == " + id + ")].status").value(state));
        mvc.perform(as(bob, get("/requests"))).andExpect(jsonPath("$.toPay[?(@.id == " + id + ")].status").value(state));
    }

    private void expectBalance(String who, long balance) throws Exception {
        mvc.perform(as(who, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(balance));
    }

    private void freeze(String email) {
        db.update("update wallets set status = 'FROZEN' where user_id = (select id from users where email = ?)", email);
    }

    private static void refused(ResultActions answer, int status, String code) throws Exception {
        answer.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }

    private static long heldBy(ResultActions answer) throws Exception {
        return ((Number) read(answer, "$.id")).longValue();
    }

    private static Object read(ResultActions answer, String path) throws Exception {
        return JsonPath.read(answer.andReturn().getResponse().getContentAsString(), path);
    }
}
