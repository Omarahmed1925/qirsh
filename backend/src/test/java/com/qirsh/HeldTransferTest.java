package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.qirsh.service.HeldTransferUpkeep;
import com.qirsh.service.TransferService;

/** Payments that wait until an admin has checked them. The limits are the ones in application.yml. */
@IntegrationTest
class HeldTransferTest extends ApiTestSupport {

    /** To someone new: 5,000 EGP. */
    static final long NEW_RECIPIENT_LIMIT = 500_000;
    /** To everyone in 24 hours: 20,000 EGP. */
    static final long DAILY_LIMIT = 2_000_000;
    static final long OVER = NEW_RECIPIENT_LIMIT + 1;

    @Autowired TransferService transfers;
    @Autowired HeldTransferUpkeep upkeep;

    String aliceEmail, bobEmail, carolEmail, adminEmail;
    String alice, bob, carol, admin;

    @BeforeEach
    void people() throws Exception {
        db.update("update payment_requests set held_transfer_id = null");
        db.update("delete from held_transfers"); // the admins' list is about everyone
        aliceEmail = newEmail();
        bobEmail = newEmail();
        carolEmail = newEmail();
        adminEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(bobEmail);
        carol = register(carolEmail);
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

    // ---------- which payments are held ----------

    @Test
    void aFirstPaymentAboveTheLimitIsHeldAndMovesNothing() throws Exception {
        topUp(alice, 1_500_000);
        idOf(send(alice, bobEmail, "" + NEW_RECIPIENT_LIMIT));
        String before = money();

        send(alice, carolEmail, "" + OVER).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.status").value("HELD"))
                .andExpect(jsonPath("$.counterparty").value(carolEmail))
                .andExpect(jsonPath("$.amount").value(OVER))
                .andExpect(jsonPath("$.currency").value("EGP"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(content().string(not(containsString("NEW_RECIPIENT"))));

        assertThat(money()).isEqualTo(before);
        assertThat(reasons()).containsExactly("NEW_RECIPIENT");
        mvc.perform(as(alice, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(2)));
    }

    @Test
    void everythingSentToSomeoneNewCountsTogether() throws Exception {
        topUp(alice, 1_500_000);
        idOf(send(alice, bobEmail, "100"));
        heldIdOf(send(alice, bobEmail, "500000"));

        idOf(send(alice, carolEmail, "100"));
        letTimePass(aliceEmail, "25 hours");
        idOf(send(alice, carolEmail, "" + OVER));
    }

    @Test
    void someoneFirstPaidLessThanADayAgoIsStillNew() throws Exception {
        topUp(alice, 1_500_000);
        idOf(send(alice, bobEmail, "100"));
        letTimePass(aliceEmail, "23 hours");
        heldIdOf(send(alice, bobEmail, "500000"));
    }

    @Test
    void aDaysTotalAboveTheLimitIsHeld() throws Exception {
        topUp(alice, 5_000_000);
        idOf(send(alice, bobEmail, "400000"));
        idOf(send(alice, carolEmail, "400000"));
        letTimePass(aliceEmail, "25 hours");

        idOf(send(alice, bobEmail, "1500000"));
        idOf(send(alice, carolEmail, "500000")); // together exactly the limit
        heldIdOf(send(alice, bobEmail, "1"));
        assertThat(reasons()).containsExactly("DAILY_TOTAL");

        letTimePass(aliceEmail, "25 hours");
        idOf(send(alice, bobEmail, "" + DAILY_LIMIT));
    }

    @Test
    void bothReasonsAreStored() throws Exception {
        topUp(alice, 5_000_000);
        heldIdOf(send(alice, bobEmail, "" + (DAILY_LIMIT + 1)));
        assertThat(reasons()).containsExactly("NEW_RECIPIENT DAILY_TOTAL");
    }

    @Test
    void heldAndReleasedPaymentsDontCountTowardsTheLimits() throws Exception {
        topUp(alice, 10_000_000);
        long both = heldIdOf(send(alice, bobEmail, "" + (DAILY_LIMIT + 1)));
        idOf(send(alice, bobEmail, "100"));
        release(admin, both).andExpect(status().isOk());

        idOf(send(alice, bobEmail, "100"));
        idOf(send(alice, bobEmail, "" + (NEW_RECIPIENT_LIMIT - 200)));
        heldIdOf(send(alice, bobEmail, "1"));
    }

    @Test
    void aReleasedPaymentCountsAsHavingPaidThatPerson() throws Exception {
        topUp(alice, 5_000_000);
        release(admin, heldIdOf(send(alice, bobEmail, "" + OVER))).andExpect(status().isOk());
        letTimePass(aliceEmail, "25 hours");
        idOf(send(alice, bobEmail, "" + OVER));
    }

    /** Otherwise a thief who had to give the money back would be trusted a day later. */
    @Test
    void someoneWhosePaymentWasReversedIsStillNew() throws Exception {
        topUp(alice, 5_000_000);
        long payment = idOf(send(alice, bobEmail, "100"));
        idOf(reverse(admin, payment));
        letTimePass(aliceEmail, "25 hours");
        heldIdOf(send(alice, bobEmail, "" + OVER));

        // Only a payment that Bob could keep makes him known.
        idOf(send(alice, bobEmail, "100"));
        letTimePass(aliceEmail, "25 hours");
        idOf(send(alice, bobEmail, "" + OVER));
    }

    @Test
    void aTopUpAndADirectTransferAreNeverHeld() throws Exception {
        idOf(topUp(alice, 100_000_000));
        transfers.transfer(walletId(aliceEmail), walletId(bobEmail), 100_000_000, UUID.randomUUID());
        assertThat(balance(bobEmail)).isEqualTo(100_000_000);
        assertThat(reasons()).isEmpty();
    }

    @Test
    void aReversalIsNeverHeldAndNeverCounts() throws Exception {
        topUp(alice, 5_000_000);
        release(admin, heldIdOf(send(alice, bobEmail, "" + (DAILY_LIMIT + 1)))).andExpect(status().isOk());
        long payment = db.queryForObject("select transfer_id from held_transfers", Long.class);
        idOf(reverse(admin, payment));
        assertThat(balance(bobEmail)).isZero();
        assertThat(reasons()).hasSize(1);

        // The money that went back left Bob's wallet, but Bob didn't pay Alice.
        topUp(bob, 5_000_000);
        idOf(send(bob, aliceEmail, "" + NEW_RECIPIENT_LIMIT));
        db.update("update transfers set created_at = created_at - interval '25 hours' where reverses_transfer_id = ?", payment);
        heldIdOf(send(bob, aliceEmail, "1"));
    }

    // ---------- payments that are refused ----------

    @Test
    void aPaymentThatWouldBeRefusedIsNotHeld() throws Exception {
        topUp(alice, OVER);
        assertNotSent(send(alice, bobEmail, "" + (OVER + 1)), "INSUFFICIENT_BALANCE",
                "Your balance is too low for this transfer.");
        assertNotSent(send(alice, aliceEmail, "" + OVER), "SAME_WALLET", "You can't send money to yourself.");
        freeze(bobEmail, true);
        assertNotSent(send(alice, bobEmail, "" + OVER), "RECIPIENT_UNAVAILABLE",
                "This wallet can't receive money right now.");
        freeze(aliceEmail, true);
        assertNotSent(send(alice, carolEmail, "" + OVER), "WALLET_FROZEN",
                "Your wallet is frozen, so it can't send money.");
        assertThat(reasons()).isEmpty();
    }

    // ---------- the same request again ----------

    @Test
    @Timeout(60)
    void theSameRequestSentManyTimesIsHeldOnce() throws Exception {
        topUp(alice, 1_000_000);
        UUID key = UUID.randomUUID();
        List<Callable<ResultActions>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            requests.add(() -> send(alice, bobEmail, "" + OVER, key));
        }

        var answers = allAtOnce(requests);

        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsOnly(202);
        assertThat(reasons()).hasSize(1);
        long held = db.queryForObject("select id from held_transfers", Long.class);
        for (var answer : answers) {
            assertThat(JsonPath.<Number>read(answer.getContentAsString(), "$.id").longValue()).isEqualTo(held);
        }
    }

    @Test
    void repeatingAHeldPaymentSaysWhatBecameOfIt() throws Exception {
        topUp(alice, 3_000_000);
        UUID released = UUID.randomUUID();
        UUID declined = UUID.randomUUID();
        long first = heldIdOf(send(alice, bobEmail, "" + OVER, released));
        long second = heldIdOf(send(alice, bobEmail, "" + OVER, declined));
        assertThat(heldIdOf(send(alice, bobEmail, "" + OVER, released))).isEqualTo(first);
        assertKeyIsReused(released);

        release(admin, first).andExpect(status().isOk());
        decline(admin, second).andExpect(status().isOk());

        long transfer = db.queryForObject("select transfer_id from held_transfers where id = ?", Long.class, first);
        String before = money();
        assertThat(idOf(send(alice, bobEmail, "" + OVER, released).andExpect(jsonPath("$.kind").value("SENT"))
                .andExpect(jsonPath("$.status").value("COMPLETED")))).isEqualTo(transfer);
        send(alice, bobEmail, "" + OVER, declined).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(second)).andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.counterparty").value(bobEmail)).andExpect(jsonPath("$.amount").value(OVER))
                .andExpect(content().string(not(containsString(adminEmail))));
        assertKeyIsReused(released);
        assertKeyIsReused(declined);
        assertThat(money()).isEqualTo(before);
    }

    /** The money may be spent and the wallet frozen by then: the answer is still about the first request. */
    @Test
    void repeatingAHeldPaymentIsNotRefused() throws Exception {
        topUp(alice, OVER);
        UUID key = UUID.randomUUID();
        long held = heldIdOf(send(alice, bobEmail, "" + OVER, key));
        idOf(send(alice, bobEmail, "2"));
        freeze(aliceEmail, true);
        assertThat(heldIdOf(send(alice, bobEmail, "" + OVER, key))).isEqualTo(held);
    }

    @Test
    void repeatingAPaymentThatWentThroughIsNotHeld() throws Exception {
        topUp(alice, 1_000_000);
        UUID key = UUID.randomUUID();
        long payment = idOf(send(alice, bobEmail, "400000", key));
        assertThat(idOf(send(alice, bobEmail, "400000", key))).isEqualTo(payment);
        assertThat(balance(bobEmail)).isEqualTo(400_000);
        assertThat(reasons()).isEmpty();
    }

    @RepeatedTest(5)
    @Timeout(60)
    void twoPeopleUsingOneKeyAtOnce() throws Exception {
        topUp(alice, OVER);
        topUp(bob, OVER);
        UUID key = UUID.randomUUID();

        var answers = allAtOnce(List.of(
                () -> send(alice, carolEmail, "" + OVER, key), () -> send(bob, adminEmail, "" + OVER, key)));

        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(202, 409);
        assertThat(answers).filteredOn(a -> a.getStatus() == 409).allSatisfy(a ->
                assertThat(a.getContentAsString()).contains("IDEMPOTENCY_KEY_REUSED"));
    }

    @RepeatedTest(5)
    @Timeout(60)
    void twoPaymentsAtOnceCantBothSlipUnderTheLimit() throws Exception {
        topUp(alice, 1_000_000);

        var answers = allAtOnce(List.of(
                () -> send(alice, bobEmail, "300000"), () -> send(alice, bobEmail, "300000")));

        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(201, 202);
        assertThat(balance(bobEmail)).isEqualTo(300_000);
    }

    // ---------- how many can wait ----------

    @Test
    void theSixthPaymentIsRefusedUntilOneIsDecided() throws Exception {
        topUp(alice, 10_000_000);
        topUp(bob, 1_000_000);
        UUID first = UUID.randomUUID();
        UUID sixth = UUID.randomUUID();
        long held = heldIdOf(send(alice, bobEmail, "" + OVER, first));
        for (int i = 2; i <= 5; i++) {
            heldIdOf(send(alice, i % 2 == 0 ? carolEmail : bobEmail, "" + OVER));
        }
        String before = money();

        assertTooManyWait(send(alice, bobEmail, "" + OVER, sixth));
        assertThat(reasons()).hasSize(5);
        assertThat(money()).isEqualTo(before);
        assertThat(heldIdOf(send(alice, bobEmail, "" + OVER, first)))
                .as("a repeated payment is no sixth one").isEqualTo(held);
        idOf(send(alice, bobEmail, "100"));
        heldIdOf(send(bob, aliceEmail, "" + OVER)); // each person has their own five

        decline(admin, held).andExpect(status().isOk());
        long next = heldIdOf(send(alice, bobEmail, "" + OVER, sixth));
        assertTooManyWait(send(alice, bobEmail, "" + OVER));
        release(admin, next).andExpect(status().isOk());
        heldIdOf(send(alice, bobEmail, "" + OVER));
        assertTooManyWait(send(alice, bobEmail, "" + OVER));
    }

    /** To two people, so only the sender's wallet is the same for all. */
    @RepeatedTest(5)
    @Timeout(60)
    void paymentsAtTheSameMomentCantGetPastTheFive() throws Exception {
        topUp(alice, 10_000_000);
        heldIdOf(send(alice, bobEmail, "" + OVER));
        heldIdOf(send(alice, bobEmail, "" + OVER));
        List<Callable<ResultActions>> requests = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            requests.add(() -> send(alice, bobEmail, "" + OVER));
            requests.add(() -> send(alice, carolEmail, "" + OVER));
        }

        var answers = allAtOnce(requests);

        assertThat(answers).filteredOn(a -> a.getStatus() == 202).hasSize(3);
        assertThat(answers).filteredOn(a -> a.getStatus() != 202).hasSize(7).allSatisfy(a ->
                assertThat(a.getContentAsString()).contains("TOO_MANY_WAITING"));
        assertThat(reasons()).hasSize(5);
    }

    // ---------- deciding ----------

    @Test
    void releasingMovesTheMoneyNow() throws Exception {
        topUp(alice, 1_000_000);
        long held = heldIdOf(send(alice, bobEmail, "600000"));
        db.update("update held_transfers set created_at = created_at - interval '3 days'");

        release(admin, held).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(held)).andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.from").value(aliceEmail)).andExpect(jsonPath("$.to").value(bobEmail))
                .andExpect(jsonPath("$.amount").value(600_000));

        assertThat(balance(aliceEmail)).isEqualTo(400_000);
        assertThat(balance(bobEmail)).isEqualTo(600_000);
        var stored = db.queryForMap("select * from held_transfers where id = ?", held);
        assertThat(stored).containsEntry("status", "RELEASED")
                .containsEntry("decided_by_user_id", userId(adminEmail));
        long transfer = (long) stored.get("transfer_id");
        assertThat(db.queryForList("""
                select wallet_id || ' ' || direction || ' ' || amount from ledger_entries where transfer_id = ? order by id
                """, String.class, transfer))
                .containsExactly(walletId(aliceEmail) + " DEBIT 600000", walletId(bobEmail) + " CREDIT 600000");
        for (String time : List.of("select created_at from transfers where id = " + transfer,
                "select decided_at from held_transfers where id = " + held)) {
            assertThat(db.queryForObject(time, OffsetDateTime.class).toInstant())
                    .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
        }
        mvc.perform(as(bob, get("/transfers"))).andExpect(jsonPath("$.items[*].id", contains((int) transfer)))
                .andExpect(jsonPath("$.items[0].kind").value("RECEIVED"));
    }

    @Test
    void decliningMovesNothing() throws Exception {
        topUp(alice, 1_000_000);
        long held = heldIdOf(send(alice, bobEmail, "600000"));
        String before = money();

        decline(admin, held).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(held)).andExpect(jsonPath("$.status").value("DECLINED"));

        assertThat(money()).isEqualTo(before);
        var stored = db.queryForMap("select * from held_transfers where id = ?", held);
        assertThat(stored).containsEntry("status", "DECLINED")
                .containsEntry("decided_by_user_id", userId(adminEmail)).containsEntry("transfer_id", null);
        assertThat(db.queryForObject("select decided_at from held_transfers", OffsetDateTime.class).toInstant())
                .isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }

    @RepeatedTest(5)
    @Timeout(60)
    void twoAdminsReleasingAtOnceMoveTheMoneyOnce() throws Exception {
        String otherAdmin = registerAdmin(newEmail());
        topUp(alice, 2_000_000);
        long held = heldIdOf(send(alice, bobEmail, "600000"));

        assertOneDecided(allAtOnce(List.of(() -> release(admin, held), () -> release(otherAdmin, held))));

        assertThat(balance(bobEmail)).isEqualTo(600_000);
    }

    @RepeatedTest(5)
    @Timeout(60)
    void releasingAndDecliningAtOnce() throws Exception {
        String otherAdmin = registerAdmin(newEmail());
        topUp(alice, 2_000_000);
        long held = heldIdOf(send(alice, bobEmail, "600000"));

        assertOneDecided(allAtOnce(List.of(() -> release(admin, held), () -> decline(otherAdmin, held))));

        assertThat(balance(bobEmail)).isEqualTo("RELEASED".equals(statusOf(held)) ? 600_000 : 0);
    }

    @RepeatedTest(10)
    @Timeout(60)
    void moneyThatIsSpentWhileItIsReleasedMovesOnce() throws Exception {
        topUp(alice, 600_000);
        idOf(send(alice, carolEmail, "100"));
        letTimePass(aliceEmail, "25 hours");
        long held = heldIdOf(send(alice, bobEmail, "599900"));

        var answers = allAtOnce(List.of(() -> release(admin, held), () -> send(alice, carolEmail, "599900")));

        boolean released = answers.getFirst().getStatus() == 200;
        assertThat(answers).extracting(MockHttpServletResponse::getStatus)
                .containsExactly(released ? new Integer[] { 200, 422 } : new Integer[] { 422, 201 });
        assertThat(statusOf(held)).isEqualTo(released ? "RELEASED" : "HELD");
        assertThat(balance(aliceEmail)).isZero();
        assertThat(balance(bobEmail)).isEqualTo(released ? 599_900 : 0);
    }

    /** Sending locks wallets, and releasing locks the held payment first. PostgreSQL would kill a deadlock. */
    @Test
    @Timeout(120)
    void releasesAndPaymentsInBothDirectionsDontDeadlock() throws Exception {
        topUp(alice, 10_000_000);
        topUp(bob, 10_000_000);
        List<Callable<ResultActions>> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) { // nobody can have more waiting
            UUID key = UUID.randomUUID();
            long there = heldIdOf(send(alice, bobEmail, "" + OVER, key));
            long back = heldIdOf(send(bob, aliceEmail, "" + OVER));
            all.add(() -> release(admin, there));
            all.add(() -> release(admin, back));
            all.add(() -> send(alice, bobEmail, "" + OVER, key));
            all.add(() -> send(bob, aliceEmail, "100"));
        }

        assertThat(allAtOnce(all)).extracting(MockHttpServletResponse::getStatus).isSubsetOf(200, 201, 202);
        assertThat(balance(aliceEmail)).isEqualTo(10_000_000 + 500);
    }

    // ---------- decisions that are refused ----------

    @Test
    void refusesAFrozenWalletAndKeepsThePayment() throws Exception {
        String message = "One of these wallets is frozen, so nothing was moved. It's still waiting.";
        topUp(alice, 2_000_000);
        long first = heldIdOf(send(alice, bobEmail, "" + OVER));
        long second = heldIdOf(send(alice, bobEmail, "" + OVER));

        freeze(aliceEmail, true);
        assertRefused(release(admin, first), 422, "WALLET_FROZEN", message);
        freeze(aliceEmail, false);
        freeze(bobEmail, true);
        assertRefused(release(admin, first), 422, "RECIPIENT_UNAVAILABLE", message);
        assertThat(statusOf(first)).isEqualTo("HELD");

        decline(admin, second).andExpect(status().isOk());
        freeze(bobEmail, false);
        release(admin, first).andExpect(status().isOk());
        assertThat(balance(bobEmail)).isEqualTo(OVER);
    }

    /** As it happens: an admin freezes the wallet with the API while the payment waits. */
    @Test
    void aWalletFrozenByAnAdminKeepsThePaymentWaiting() throws Exception {
        topUp(alice, 2_000_000);
        long held = heldIdOf(send(alice, bobEmail, "" + OVER));
        String before = money();

        for (String person : List.of(aliceEmail, bobEmail)) {
            change(person, "freeze");
            assertRefused(release(admin, held), 422, person.equals(aliceEmail) ? "WALLET_FROZEN" : "RECIPIENT_UNAVAILABLE",
                    "One of these wallets is frozen, so nothing was moved. It's still waiting.");
            assertThat(statusOf(held)).isEqualTo("HELD");
            assertThat(money()).isEqualTo(before);
            change(person, "unfreeze");
        }

        release(admin, held).andExpect(status().isOk());
        assertThat(balance(bobEmail)).isEqualTo(OVER);
    }

    @Test
    void refusesWhenTheMoneyIsSpent() throws Exception {
        topUp(alice, OVER);
        long held = heldIdOf(send(alice, bobEmail, "" + OVER));
        idOf(send(alice, carolEmail, "1"));

        assertRefused(release(admin, held), 422, "INSUFFICIENT_BALANCE",
                aliceEmail + " doesn't have enough money now, so nothing was moved. It's still waiting.");
        assertThat(statusOf(held)).isEqualTo("HELD");
    }

    @Test
    void refusesToDecideTwice() throws Exception {
        String message = "Someone already decided about this payment, so nothing more was done.";
        topUp(alice, 5_000_000);
        long released = heldIdOf(send(alice, bobEmail, "" + OVER));
        long declined = heldIdOf(send(alice, bobEmail, "" + OVER));
        release(admin, released).andExpect(status().isOk());
        decline(admin, declined).andExpect(status().isOk());

        for (long id : List.of(released, declined)) {
            assertRefused(release(admin, id), 409, "ALREADY_DECIDED", message);
            assertRefused(decline(admin, id), 409, "ALREADY_DECIDED", message);
        }
    }

    @Test
    void refusesTheAdminsOwnPayments() throws Exception {
        String message = "You can't decide about your own payment. Ask another admin.";
        topUp(admin, 1_000_000);
        topUp(alice, 1_000_000);
        long sent = heldIdOf(send(admin, bobEmail, "" + OVER));
        long received = heldIdOf(send(alice, adminEmail, "" + OVER));

        for (long id : List.of(sent, received)) {
            assertRefused(release(admin, id), 422, "OWN_TRANSFER", message);
            assertRefused(decline(admin, id), 422, "OWN_TRANSFER", message);
        }
        String otherAdmin = registerAdmin(newEmail());
        release(otherAdmin, sent).andExpect(status().isOk());
        decline(otherAdmin, received).andExpect(status().isOk());
    }

    @Test
    void refusesAPaymentThatDoesntExist() throws Exception {
        String message = "This held payment doesn't exist.";
        assertRefused(release(admin, Long.MAX_VALUE), 404, "HELD_TRANSFER_NOT_FOUND", message);
        assertRefused(decline(admin, Long.MAX_VALUE), 404, "HELD_TRANSFER_NOT_FOUND", message);
    }

    @Test
    void onlyAdminsMayDecide() throws Exception {
        topUp(alice, 1_000_000);
        String path = "/admin/held-transfers";
        long held = heldIdOf(send(alice, bobEmail, "" + OVER));
        String before = money();

        for (String token : new String[] { null, alice, bob }) {
            for (var request : List.of(get(path), post(path + "/" + held + "/release"), post(path + "/" + held + "/decline"))) {
                mvc.perform(token == null ? request : as(token, request))
                        .andExpect(token == null ? status().isUnauthorized() : status().isForbidden())
                        .andExpect(jsonPath("$.code").value(token == null ? "UNAUTHORIZED" : "FORBIDDEN"));
            }
        }
        mvc.perform(get("/transfers/held")).andExpect(status().isUnauthorized());
        assertThat(statusOf(held)).isEqualTo("HELD");
        assertThat(money()).isEqualTo(before);
    }

    /** The limits here are 150 in a minute and 155 in a day. */
    @Test
    @Timeout(120)
    void someoneCanSendOnlySoManyPayments() throws Exception {
        topUp(alice, 1_000_000);
        UUID first = UUID.randomUUID();
        long payment = idOf(send(alice, bobEmail, "1", first));
        long from = walletId(aliceEmail), to = walletId(bobEmail);
        for (int i = 1; i < 150; i++) {
            transfers.transfer(from, to, 1, UUID.randomUUID());
        }
        String before = money();
        assertTooManyPayments("You sent 150 payments in a minute, which is the most. Try again in 1 minute.");
        assertThat(money()).isEqualTo(before);
        assertThat(idOf(send(alice, bobEmail, "1", first))).as("a repeated payment is no new one").isEqualTo(payment);
        idOf(send(bob, aliceEmail, "1")); // everyone has their own
        idOf(topUp(alice, 1));

        letTimePass(aliceEmail, "2 minutes");
        for (int i = 0; i < 5; i++) {
            idOf(send(alice, bobEmail, "1"));
        }
        assertTooManyPayments("You sent 155 payments in 24 hours, which is the most. Try again in 24 hours.");
        letTimePass(aliceEmail, "24 hours");
        idOf(send(alice, bobEmail, "1"));
    }

    private void assertTooManyPayments(String message) throws Exception {
        send(alice, bobEmail, "1").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_PAYMENTS")).andExpect(jsonPath("$.detail").value(message))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists("Retry-After"));
    }

    // ---------- payments that end without a decision ----------

    @Test
    void theSenderCancelsAPaymentThatWaits() throws Exception {
        topUp(alice, 9_000_000);
        UUID key = UUID.randomUUID();
        long held = heldIdOf(send(alice, bobEmail, "" + OVER, key));
        String before = money();
        for (String other : List.of(bob, carol, admin)) {
            assertRefused(cancel(other, held), 404, "HELD_TRANSFER_NOT_FOUND", "This held payment doesn't exist.");
        }
        assertThat(statusOf(held)).isEqualTo("HELD");

        for (int i = 0; i < 2; i++) { // the answer to the first may have been lost
            cancel(alice, held).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(held))
                    .andExpect(jsonPath("$.status").value("CANCELLED")).andExpect(jsonPath("$.counterparty").value(bobEmail));
        }
        assertThat(money()).isEqualTo(before);
        String late = "The sender cancelled this payment, so nothing was done.";
        assertRefused(release(admin, held), 409, "ALREADY_DECIDED", late);
        assertRefused(decline(admin, held), 409, "ALREADY_DECIDED", late);
        mvc.perform(as(alice, get("/transfers/held"))).andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(as(admin, get("/admin/held-transfers"))).andExpect(jsonPath("$.items", hasSize(0)));
        send(alice, bobEmail, "" + OVER, key).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(money()).isEqualTo(before);
    }

    @Test
    void aPaymentThatEndedCantBeCancelled() throws Exception {
        topUp(alice, 9_000_000);
        long released = heldIdOf(send(alice, bobEmail, "" + OVER));
        long declined = heldIdOf(send(alice, bobEmail, "" + OVER));
        release(admin, released).andExpect(status().isOk());
        decline(admin, declined).andExpect(status().isOk());
        assertRefused(cancel(alice, released), 409, "ALREADY_DECIDED", "This payment was just released, so it was sent.");
        assertRefused(cancel(alice, declined), 409, "ALREADY_DECIDED", "This payment had already ended. No money moved.");
        mvc.perform(post("/transfers/held/" + released + "/cancel")).andExpect(status().isUnauthorized());
    }

    @Test
    void aFrozenSenderCanStillCancel() throws Exception {
        topUp(alice, 1_000_000);
        long held = heldIdOf(send(alice, bobEmail, "" + OVER));
        freeze(aliceEmail, true);
        cancel(alice, held).andExpect(status().isOk());
    }

    @RepeatedTest(5)
    @Timeout(60)
    void cancellingAndReleasingAtOnce() throws Exception {
        topUp(alice, 2_000_000);
        long held = heldIdOf(send(alice, bobEmail, "600000"));
        var answers = allAtOnce(List.of(() -> cancel(alice, held), () -> release(admin, held)));
        boolean cancelled = answers.getFirst().getStatus() == 200;
        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
        assertThat(statusOf(held)).isEqualTo(cancelled ? "CANCELLED" : "RELEASED");
        assertThat(balance(bobEmail)).isEqualTo(cancelled ? 0 : 600_000);
    }

    @Test
    void aPaymentNobodyDecidesAboutExpiresAfterAWeek() throws Exception {
        topUp(alice, 9_000_000);
        long old = heldIdOf(send(alice, bobEmail, "" + OVER));
        long newer = heldIdOf(send(alice, bobEmail, "" + OVER));
        db.update("update held_transfers set created_at = now() - interval '7 days 1 minute' where id = ?", old);
        db.update("update held_transfers set created_at = now() - interval '6 days 23 hours' where id = ?", newer);
        String before = money();

        upkeep.expireOld();

        assertThat(statusOf(old)).isEqualTo("EXPIRED");
        assertThat(statusOf(newer)).isEqualTo("HELD");
        assertThat(money()).isEqualTo(before);
        assertRefused(release(admin, old), 409, "ALREADY_DECIDED", "This payment waited too long and ended, so nothing was done.");
        mvc.perform(as(alice, get("/transfers/held"))).andExpect(jsonPath("$.items[*].status", contains("HELD", "EXPIRED")));
    }

    @Test
    void adminsGetOneEmailAnHourAboutWhatIsNew() throws Exception {
        db.update("delete from notices");
        db.update("update users set role = 'USER' where email <> ?", adminEmail);
        String frozenAdmin = newEmail();
        registerAdmin(frozenAdmin);
        freeze(frozenAdmin, true);
        topUp(alice, 9_000_000);
        upkeep.tellAdmins();
        assertThat(notices()).isEmpty();

        heldIdOf(send(alice, bobEmail, "" + OVER));
        heldIdOf(send(alice, carolEmail, "" + OVER));
        upkeep.tellAdmins();
        upkeep.tellAdmins();
        assertThat(notices()).containsExactly(adminEmail + ": 2 payments are waiting for a check");
        assertThat(db.queryForObject("select text from notices", String.class)).contains("http://localhost:5173/#admin")
                .doesNotContain(aliceEmail).doesNotContain(bobEmail);

        heldIdOf(send(alice, bobEmail, "" + OVER));
        upkeep.tellAdmins();
        assertThat(notices()).as("the last email is less than an hour old").hasSize(1);
        db.update("update held_transfers set admins_told_at = admins_told_at - interval '61 minutes'");
        upkeep.tellAdmins();
        assertThat(notices()).hasSize(2).last().isEqualTo(adminEmail + ": A payment is waiting for a check");
    }

    private List<String> notices() {
        return db.queryForList("select email || ': ' || subject from notices order by id", String.class);
    }

    private ResultActions cancel(String token, long heldId) throws Exception {
        return mvc.perform(as(token, post("/transfers/held/" + heldId + "/cancel")));
    }

    // ---------- lists ----------

    @Test
    void theSenderSeesTheirOwnHeldPaymentsAndNobodyElseDoes() throws Exception {
        topUp(alice, 9_000_000);
        long forgotten = heldIdOf(send(alice, bobEmail, "500001"));
        long declined = heldIdOf(send(alice, bobEmail, "500002"));
        long released = heldIdOf(send(alice, bobEmail, "500003"));
        long waiting = heldIdOf(send(alice, carolEmail, "500004"));
        decline(admin, forgotten);
        decline(admin, declined);
        release(admin, released);
        db.update("update held_transfers set decided_at = now() - interval '7 days 1 minute' where id = ?", forgotten);
        db.update("update held_transfers set decided_at = now() - interval '6 days 23 hours' where id = ?", declined);

        mvc.perform(as(alice, get("/transfers/held"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains((int) waiting, (int) declined)))
                .andExpect(jsonPath("$.items[0].status").value("HELD"))
                .andExpect(jsonPath("$.items[0].counterparty").value(carolEmail))
                .andExpect(jsonPath("$.items[0].amount").value(500_004))
                .andExpect(jsonPath("$.items[0].currency").value("EGP"))
                .andExpect(jsonPath("$.items[0].createdAt").isNotEmpty())
                .andExpect(jsonPath("$.items[1].status").value("DECLINED"))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items[0].length()").value(7))
                .andExpect(content().string(not(containsString("NEW_RECIPIENT"))))
                .andExpect(content().string(not(containsString(adminEmail))));
        for (String other : List.of(bob, carol)) {
            mvc.perform(as(other, get("/transfers/held"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(0)));
        }
    }

    @Test
    void theSendersListEndsAfterFifty() throws Exception {
        topUp(alice, OVER);
        heldIdOf(send(alice, bobEmail, "" + OVER));
        copies(50);
        long newest = db.queryForObject("select max(id) from held_transfers", Long.class);

        mvc.perform(as(alice, get("/transfers/held"))).andExpect(jsonPath("$.items", hasSize(50)))
                .andExpect(jsonPath("$.items[0].id").value(newest)).andExpect(jsonPath("$.hasMore").value(true));
    }

    @Test
    void adminsSeeWhatIsWaitingOldestFirst() throws Exception {
        topUp(alice, 9_000_000);
        long first = heldIdOf(send(alice, bobEmail, "" + OVER));
        long second = heldIdOf(send(alice, carolEmail, "" + (DAILY_LIMIT + 1)));
        long third = heldIdOf(send(alice, carolEmail, "" + OVER));
        decline(admin, heldIdOf(send(alice, carolEmail, "" + OVER)));
        release(admin, heldIdOf(send(alice, carolEmail, "" + OVER)));

        mvc.perform(as(admin, get("/admin/held-transfers?size=2"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains((int) first, (int) second)))
                .andExpect(jsonPath("$.items[0].from").value(aliceEmail))
                .andExpect(jsonPath("$.items[0].to").value(bobEmail))
                .andExpect(jsonPath("$.items[0].amount").value(OVER))
                .andExpect(jsonPath("$.items[0].createdAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].reasons", contains("NEW_RECIPIENT")))
                .andExpect(jsonPath("$.items[1].reasons", contains("NEW_RECIPIENT", "DAILY_TOTAL")))
                .andExpect(jsonPath("$.hasMore").value(true));
        mvc.perform(as(admin, get("/admin/held-transfers?size=2&page=1")))
                .andExpect(jsonPath("$.items[*].id", contains((int) third)))
                .andExpect(jsonPath("$.hasMore").value(false));
        for (String wrong : List.of("size=101", "size=0", "page=-1")) {
            mvc.perform(as(admin, get("/admin/held-transfers?" + wrong))).andExpect(status().isBadRequest());
        }
    }

    // ---------- the database ----------

    @Test
    void theDatabaseItselfRefusesAWrongHeldPayment() throws Exception {
        topUp(alice, 2_000);
        long payment = idOf(send(alice, bobEmail, "1000"));
        String insert = """
                insert into held_transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, new_recipient,
                                            daily_total, status, transfer_id, decided_by_user_id, decided_at)
                select from_wallet_id, to_wallet_id, amount, gen_random_uuid(), %s from transfers where id = ?
                """;
        String decided = userId(adminEmail) + ", now()";

        assertThatThrownBy(() -> db.update(insert.formatted("false, false, 'HELD', null, null, null"), payment))
                .hasMessageContaining("held_transfers_has_reason");
        assertThatThrownBy(() -> db.update(insert.formatted("true, false, 'RELEASED', null, " + decided), payment))
                .hasMessageContaining("held_transfers_released_has_transfer");
        assertThatThrownBy(() -> db.update(insert.formatted("true, false, 'DECLINED', id, " + decided), payment))
                .hasMessageContaining("held_transfers_released_has_transfer");
        assertThatThrownBy(() -> db.update(insert.formatted("true, false, 'DECLINED', null, null, null"), payment))
                .hasMessageContaining("held_transfers_decided_has_admin");
        assertThatThrownBy(() -> db.update(insert.formatted("true, false, 'RELEASED', id, " + decided)
                .replace("amount, gen", "amount + 1, gen"), payment))
                .hasMessageContaining("held_transfers_transfer_has_same_amount");

        String released = insert.formatted("true, false, 'RELEASED', id, " + decided);
        assertThat(db.update(released, payment)).isEqualTo(1);
        assertThatThrownBy(() -> db.update(released, payment)).hasMessageContaining("held_transfers_transfer_id_key");
    }

    // ---------- helpers ----------

    private ResultActions release(String token, long heldId) throws Exception {
        return mvc.perform(as(token, post("/admin/held-transfers/" + heldId + "/release")));
    }

    private ResultActions decline(String token, long heldId) throws Exception {
        return mvc.perform(as(token, post("/admin/held-transfers/" + heldId + "/decline")));
    }

    /** Freezes or unfreezes someone's wallet the way an admin does. */
    private void change(String email, String action) throws Exception {
        mvc.perform(as(admin, post("/admin/wallets/" + walletId(email) + "/" + action))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Reported stolen\"}"))
                .andExpect(status().isOk());
    }

    private static void assertTooManyWait(ResultActions answer) throws Exception {
        assertNotSent(answer, "TOO_MANY_WAITING",
                "You already have 5 payments waiting for a check. Try again when one has been decided.");
    }

    /** The id of a transfer that was made. */
    private static long idOf(ResultActions answer) throws Exception {
        return readId(answer.andExpect(status().isCreated()));
    }

    /** The id of a payment that waits. */
    private static long heldIdOf(ResultActions answer) throws Exception {
        return readId(answer.andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("HELD")));
    }

    private static long readId(ResultActions answer) throws Exception {
        return JsonPath.<Number>read(answer.andReturn().getResponse().getContentAsString(), "$.id").longValue();
    }

    private static void assertNotSent(ResultActions answer, String code, String message) throws Exception {
        answer.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.detail").value(message));
    }

    private void assertKeyIsReused(UUID key) throws Exception {
        for (var other : List.of(send(alice, bobEmail, "" + (OVER + 1), key), send(alice, bobEmail, "1", key),
                send(alice, carolEmail, "" + OVER, key), send(bob, aliceEmail, "" + OVER, key))) {
            other.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        }
    }

    private static void assertOneDecided(List<MockHttpServletResponse> answers) throws Exception {
        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(200, 409);
        for (var answer : answers) {
            if (answer.getStatus() == 409) {
                assertThat(JsonPath.<String>read(answer.getContentAsString(), "$.code")).isEqualTo("ALREADY_DECIDED");
            }
        }
    }

    private void assertRefused(ResultActions answer, int status, String code, String message) throws Exception {
        answer.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.detail").value(message));
    }

    /** Changes when money moves, or when anything is written about money that moved. */
    private String money() {
        return db.queryForObject("""
                select (select count(*) from transfers) || ' ' || (select count(*) from ledger_entries) || ' '
                    || (select count(*) from outbox_events) || ' '
                    || (select string_agg(id || ':' || balance, ',' order by id) from wallets)""", String.class);
    }

    /** Why each payment was held, oldest first. */
    private List<String> reasons() {
        return db.queryForList("""
                select concat_ws(' ', case when new_recipient then 'NEW_RECIPIENT' end,
                                      case when daily_total then 'DAILY_TOTAL' end)
                from held_transfers order by id""", String.class);
    }

    private String statusOf(long heldId) {
        return db.queryForObject("select status from held_transfers where id = ?", String.class, heldId);
    }

    /** More payments like the only one that is held. */
    private void copies(int number) {
        db.update("""
                insert into held_transfers (from_wallet_id, to_wallet_id, amount, idempotency_key, new_recipient, daily_total)
                select from_wallet_id, to_wallet_id, amount, gen_random_uuid(), true, false
                from held_transfers, generate_series(1, ?)""", number);
    }

    /** Makes everything this person sent older. */
    private void letTimePass(String email, String time) {
        db.update("update transfers set created_at = created_at - ?::interval where from_wallet_id = ?", time, walletId(email));
    }

    private void freeze(String email, boolean frozen) {
        db.update("update wallets set status = ? where id = ?", frozen ? "FROZEN" : "ACTIVE", walletId(email));
    }

    private long userId(String email) {
        return db.queryForObject("select id from users where email = ?", Long.class, email);
    }

    private long walletId(String email) {
        return db.queryForObject("select id from wallets where user_id = ?", Long.class, userId(email));
    }

    private long balance(String email) {
        return db.queryForObject("select balance from wallets where id = ?", Long.class, walletId(email));
    }

    /** Runs each on its own thread, released together. The answers are in the order of the requests. */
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
