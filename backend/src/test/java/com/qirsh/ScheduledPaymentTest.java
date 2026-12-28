package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.qirsh.model.Repeats;
import com.qirsh.model.ScheduledPayment;
import com.qirsh.service.ScheduledPaymentService;

@IntegrationTest
class ScheduledPaymentTest extends ApiTestSupport {

    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("Africa/Cairo"));

    private static final String ALICES_WALLET =
            "select w.id from wallets w join users u on u.id = w.user_id where u.email = ?";

    @Autowired ScheduledPaymentService service;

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
    void aPlannedPaymentIsPaidOnItsDayAndOnlyOnce() throws Exception {
        long id = plan(50_000, "Rent", "MONTHLY");
        service.payDue();
        expectBalance(bob, 0);
        comesDue(id, 0);
        service.payDue();
        service.payDue();
        expectBalance(bob, 50_000);
        expectBalance(alice, 950_000);
        mvc.perform(as(bob, get("/transfers"))).andExpect(jsonPath("$.items[0].note").value("Rent"));
        list(alice).andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].lastMissedOn").isEmpty())
                .andExpect(jsonPath("$.items[0].counterparty").value(bobEmail));
        assertThat(nextOn(id)).isAfter(TODAY);
        assertThat(lastNotice()).contains("We sent 500.00 EGP to " + bobEmail, "The next one is on").doesNotContain("Rent");
    }

    @Test
    void onePlannedOnceEndsWhenItIsPaid() throws Exception {
        long id = plan(50_000, null, "ONCE");
        comesDue(id, 0);
        service.payDue();
        expectBalance(bob, 50_000);
        list(alice).andExpect(jsonPath("$.items", hasSize(0)));
        assertThat(lastNotice()).doesNotContain("next one");
    }

    @Test
    void manyRunsAtOncePayOnce() throws Exception {
        long id = plan(50_000, null, "WEEKLY");
        comesDue(id, 0);
        Callable<Void> run = () -> { service.payDue(); return null; };
        try (var threads = Executors.newFixedThreadPool(5)) {
            for (var done : threads.invokeAll(Collections.nCopies(5, run))) {
                done.get();
            }
        }
        expectBalance(bob, 50_000);
    }

    @Test
    void weeksThatWereMissedArePaidOnce() throws Exception {
        long id = plan(50_000, null, "WEEKLY");
        comesDue(id, 24);
        service.payDue();
        expectBalance(bob, 50_000);
        assertThat(nextOn(id)).isEqualTo(TODAY.plusDays(3)) /* 28 days after the first */;
    }

    @Test
    void onePaymentThatCantBeMadeIsLeftOutAndTheOwnerHearsWhy() throws Exception {
        long id = plan(2_000_000, null, "MONTHLY");
        comesDue(id, 0);
        service.payDue();
        service.payDue();
        expectBalance(alice, 1_000_000);
        list(alice).andExpect(jsonPath("$.items[0].lastMissedOn").value(TODAY.minusDays(1).toString()));
        assertThat(lastNotice()).contains("We couldn't send 20,000.00 EGP", "balance", "No money moved", "The next one is on");
        assertThat(notices()).isEqualTo(1);
    }

    @Test
    void aFrozenWalletPaysNothing() throws Exception {
        long id = plan(50_000, null, "ONCE");
        comesDue(id, 0);
        freeze();
        service.payDue();
        expectBalance(bob, 0);
        assertThat(lastNotice()).contains("frozen");
    }

    @Test
    void anUnusualOneWaitsForACheck() throws Exception {
        long id = plan(600_000, null, "ONCE");
        comesDue(id, 0);
        service.payDue();
        expectBalance(bob, 0);
        mvc.perform(as(alice, get("/transfers/held"))).andExpect(jsonPath("$.items[0].amount").value(600_000));
        assertThat(lastNotice()).contains("someone checks it first");
    }

    @Test
    void itWaitsWhenTooManyPaymentsWereSent() throws Exception {
        long id = plan(50_000, null, "ONCE");
        comesDue(id, 0);
        send(alice, bobEmail, "1000").andExpect(status().isCreated());
        // The tests' own limit is 150 in a minute.
        db.update("""
                insert into transfers (from_wallet_id, to_wallet_id, amount, status, idempotency_key)
                select t.from_wallet_id, t.to_wallet_id, t.amount, t.status, gen_random_uuid()
                from transfers t cross join generate_series(1, 149) where t.from_wallet_id = (%s)
                """.formatted(ALICES_WALLET), aliceEmail);
        service.payDue();
        expectBalance(bob, 1_000);
        assertThat(notices()).isZero();
        // Made up without entries in the ledger, so they must be gone before the books are checked.
        db.update("delete from transfers t where t.from_wallet_id = (" + ALICES_WALLET + ") and not exists "
                + "(select 1 from ledger_entries e where e.transfer_id = t.id)", aliceEmail);
        service.payDue();
        expectBalance(bob, 51_000);
    }

    @Test
    void aStoppedOneIsNeverPaidAndOnlyItsOwnerStopsIt() throws Exception {
        long id = plan(50_000, null, "MONTHLY");
        stop(bob, id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SCHEDULED_PAYMENT_NOT_FOUND"));
        comesDue(id, 0);
        freeze();
        stop(alice, id).andExpect(status().isNoContent());
        stop(alice, id).andExpect(status().isNoContent());
        service.payDue();
        assertThat(notices()).isZero();
        list(alice).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void theOwnerHearsOfANewPlan() throws Exception {
        plan(50_000, "Click evil.example", "MONTHLY");
        assertThat(lastNotice()).contains("You planned to send 500.00 EGP to " + bobEmail).doesNotContain("evil");
    }

    @Test
    void aSuspendedOwnersMoneyStays() throws Exception {
        long id = plan(50_000, null, "ONCE");
        comesDue(id, 0);
        db.update("update users set status = 'SUSPENDED' where email = ?", aliceEmail);
        service.payDue();
        expectBalance(bob, 0);
        assertThat(lastNotice()).contains("suspended");
    }

    @Test
    void aNewPasswordStopsEverythingThatWasPlanned() throws Exception {
        long id = plan(50_000, null, "MONTHLY");
        plan(60_000, null, "ONCE");
        comesDue(id, 0);
        db.update("update sent_emails set sent_at = sent_at - interval '2 minutes' where email = ?", aliceEmail);
        alice = register(aliceEmail); // the same link sets a new password
        list(alice).andExpect(jsonPath("$.items", hasSize(0)));
        service.payDue();
        expectBalance(bob, 0);
        assertThat(lastNotice()).contains("stopped", "2 payments");
    }

    @Test
    void nobodyPlansMoreThan20TimesADay() throws Exception {
        for (int i = 1; i <= 20; i++) {
            stop(alice, plan(i * 100, null, "ONCE"));
        }
        refused(tryToPlan(bobEmail, 9_999, null, "ONCE", TODAY.plusDays(1)), 422, "TOO_MANY_PLANNED");
        db.update("update scheduled_payments set created_at = now() - interval '25 hours'");
        plan(9_999, null, "ONCE");
    }

    @Test
    void theSamePlanAgainIsTheOneThereIs() throws Exception {
        long id = plan(50_000, "Rent", "MONTHLY");
        assertThat(plan(50_000, "Rent", "MONTHLY")).isEqualTo(id);
        assertThat(plan(50_000, "Rent", "WEEKLY")).isNotEqualTo(id);
        list(bob).andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void refusesWhatCantBePlanned() throws Exception {
        refused(tryToPlan(aliceEmail, 100, null, "ONCE", TODAY.plusDays(1)), 422, "SAME_WALLET");
        refused(tryToPlan(newEmail(), 100, null, "ONCE", TODAY.plusDays(1)), 404, "RECIPIENT_NOT_FOUND");
        refused(tryToPlan(bobEmail, 100, null, "ONCE", TODAY), 422, "DAY_NOT_POSSIBLE");
        refused(tryToPlan(bobEmail, 100, null, "ONCE", TODAY.plusYears(1).plusDays(1)), 422, "DAY_NOT_POSSIBLE");
        tryToPlan(bobEmail, 0, null, "ONCE", TODAY.plusDays(1)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.amount").exists());
        tryToPlan(bobEmail, 100, null, "DAILY", TODAY.plusDays(1)).andExpect(status().isBadRequest());
        for (int i = 1; i <= 20; i++) {
            plan(i * 100, null, "ONCE");
        }
        refused(tryToPlan(bobEmail, 9_999, null, "ONCE", TODAY.plusDays(1)), 422, "TOO_MANY_PLANNED");
        freeze();
        refused(tryToPlan(bobEmail, 100, null, "ONCE", TODAY.plusDays(2)), 422, "WALLET_FROZEN");
        mvc.perform(get("/scheduled-payments")).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @CsvSource({
            "MONTHLY, 2027-01-31, 2027-01-31, 2027-02-28", "MONTHLY, 2027-01-31, 2027-02-28, 2027-03-31",
            "MONTHLY, 2028-01-31, 2028-01-31, 2028-02-29", "MONTHLY, 2027-01-15, 2027-04-20, 2027-05-15",
            "MONTHLY, 2027-01-31, 2027-04-30, 2027-05-31", "MONTHLY, 2027-11-30, 2027-12-30, 2028-01-30",
            "WEEKLY, 2027-01-01, 2027-01-01, 2027-01-08", "WEEKLY, 2027-01-01, 2027-01-14, 2027-01-15",
            "WEEKLY, 2027-01-01, 2027-01-15, 2027-01-22" })
    void theNextDay(Repeats repeats, LocalDate start, LocalDate paidOn, LocalDate next) {
        var payment = new ScheduledPayment(1, 2, 100, null, repeats, start);
        payment.moveOn(paidOn);
        assertThat(payment.getNextOn()).isEqualTo(next);
    }

    private long plan(long amount, String note, String repeats) throws Exception {
        var answer = tryToPlan(bobEmail, amount, note, repeats, TODAY.plusDays(1)).andExpect(status().isCreated());
        return ((Number) JsonPath.read(answer.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    private ResultActions tryToPlan(String to, long amount, String note, String repeats, LocalDate on) throws Exception {
        return mvc.perform(as(alice, post("/scheduled-payments")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"toEmail\":\"%s\",\"amount\":%d,\"note\":%s,\"repeats\":\"%s\",\"firstOn\":\"%s\"}"
                        .formatted(to, amount, note == null ? null : '"' + note + '"', repeats, on)));
    }

    /** Its first day was yesterday or earlier, so it is due at any hour. */
    private void comesDue(long id, int daysBeforeYesterday) {
        LocalDate day = TODAY.minusDays(1 + daysBeforeYesterday);
        db.update("update scheduled_payments set starts_on = ?, next_on = ? where id = ?", day, day, id);
    }

    private LocalDate nextOn(long id) {
        return db.queryForObject("select next_on from scheduled_payments where id = ?", LocalDate.class, id);
    }

    private String lastNotice() {
        return db.queryForObject("select text from notices where email = ? order by id desc limit 1", String.class, aliceEmail);
    }

    private long notices() {
        return db.queryForObject("select count(*) from notices where email = ? and subject <> 'You planned a payment'", Long.class, aliceEmail);
    }

    private ResultActions stop(String who, long id) throws Exception {
        return mvc.perform(as(who, post("/scheduled-payments/" + id + "/stop")));
    }

    private ResultActions list(String who) throws Exception {
        return mvc.perform(as(who, get("/scheduled-payments"))).andExpect(status().isOk());
    }

    private void expectBalance(String who, long balance) throws Exception {
        mvc.perform(as(who, get("/wallets/me"))).andExpect(jsonPath("$.balance").value(balance));
    }

    private void freeze() {
        db.update("update wallets set status = 'FROZEN' where user_id = (select id from users where email = ?)", aliceEmail);
    }

    private static void refused(ResultActions answer, int status, String code) throws Exception {
        answer.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }
}
