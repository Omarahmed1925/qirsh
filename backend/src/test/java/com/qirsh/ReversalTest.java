package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class ReversalTest extends ApiTestSupport {

    String aliceEmail, bobEmail, adminEmail;
    String alice, bob, admin;

    @BeforeEach
    void people() throws Exception {
        aliceEmail = newEmail();
        bobEmail = newEmail();
        adminEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(bobEmail);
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

    @Test
    void movesAPaymentBackAsANewLinkedTransfer() throws Exception {
        topUp(alice, 50_000);
        long payment = idOf(send(alice, bobEmail, "15000"));

        ResultActions answer = reverse(admin, payment).andExpect(status().isCreated())
                .andExpect(jsonPath("$.from").value(bobEmail)).andExpect(jsonPath("$.to").value(aliceEmail))
                .andExpect(jsonPath("$.amount").value(15_000))
                .andExpect(jsonPath("$.reversesTransferId").value(payment))
                .andExpect(jsonPath("$.admin").value(adminEmail));
        long reversal = idOf(answer);

        assertThat(balance(aliceEmail)).isEqualTo(50_000);
        assertThat(balance(bobEmail)).isZero();
        assertThat(db.queryForList("""
                select u.email || ' ' || e.direction || ' ' || e.amount from ledger_entries e
                join wallets w on w.id = e.wallet_id join users u on u.id = w.user_id
                where e.transfer_id = ? order by e.id
                """, String.class, reversal))
                .containsExactly(bobEmail + " DEBIT 15000", aliceEmail + " CREDIT 15000");
        assertThat(db.queryForMap("select reverses_transfer_id, reversed_by_user_id from transfers where id = ?", reversal))
                .containsEntry("reverses_transfer_id", payment)
                .containsEntry("reversed_by_user_id", userId(adminEmail));
    }

    @Test
    void movesATopUpBackToTheSystemWallet() throws Exception {
        long topUp = idOf(topUp(bob, 7_000));
        long before = systemBalance();

        reverse(admin, topUp).andExpect(status().isCreated())
                .andExpect(jsonPath("$.from").value(bobEmail)).andExpect(jsonPath("$.to").isEmpty());

        assertThat(balance(bobEmail)).isZero();
        assertThat(systemBalance()).isEqualTo(before + 7_000);
    }

    /** Otherwise an admin would have to unfreeze a thief's wallet first, and the thief could spend the money. */
    @Test
    void getsPastAFreezeAndTheWalletStaysFrozen() throws Exception {
        long topUp = idOf(topUp(alice, 2_000));
        long payment = idOf(send(alice, bobEmail, "1000"));

        freeze(bobEmail);
        reverse(admin, payment).andExpect(status().isCreated());
        assertThat(List.of(balance(aliceEmail), balance(bobEmail))).containsExactly(2_000L, 0L);
        assertThat(isFrozen(bobEmail)).isTrue();

        long second = idOf(send(alice, adminEmail, "500"));
        freeze(aliceEmail);
        reverse(registerAdmin(newEmail()), second).andExpect(status().isCreated());
        assertThat(balance(aliceEmail)).isEqualTo(2_000);
        reverse(admin, topUp).andExpect(status().isCreated());
        assertThat(balance(aliceEmail)).isZero();
        assertThat(isFrozen(aliceEmail)).isTrue();
    }

    /** Bob has nothing left after the first reversal. The second must still hear that it was reversed already. */
    @RepeatedTest(10)
    @Timeout(60)
    void twoAdminsReversingAtOnceMoveTheMoneyOnce() throws Exception {
        String otherAdmin = registerAdmin(newEmail());
        topUp(alice, 15_000);
        long payment = idOf(send(alice, bobEmail, "15000"));

        List<MockHttpServletResponse> answers = allAtOnce(List.of(
                () -> reverse(admin, payment), () -> reverse(otherAdmin, payment)));

        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(201, 409);
        for (var answer : answers) {
            if (answer.getStatus() == 409) {
                assertThat(JsonPath.<String>read(answer.getContentAsString(), "$.code")).isEqualTo("ALREADY_REVERSED");
            }
        }
        assertThat(balance(aliceEmail)).isEqualTo(15_000);
        assertThat(balance(bobEmail)).isZero();
        assertThat(reversalsOf(payment)).isEqualTo(1);
    }

    @RepeatedTest(10)
    @Timeout(60)
    void moneyThatIsSpentWhileItIsReversedMovesOnlyOnce() throws Exception {
        String carolEmail = newEmail();
        register(carolEmail);
        topUp(alice, 15_000);
        long payment = idOf(send(alice, bobEmail, "15000"));

        List<MockHttpServletResponse> answers = allAtOnce(List.of(
                () -> reverse(admin, payment), () -> send(bob, carolEmail, "15000")));

        assertThat(answers).extracting(MockHttpServletResponse::getStatus).containsExactlyInAnyOrder(201, 422);
        assertThat(balance(bobEmail)).isZero();
        assertThat(balance(aliceEmail) + balance(carolEmail)).isEqualTo(15_000);
    }

    /** Without a fixed locking order, PostgreSQL kills some of these with "deadlock detected". */
    @Test
    @Timeout(120)
    void reversalsAndPaymentsInBothDirectionsDontDeadlock() throws Exception {
        topUp(alice, 100_000);
        topUp(bob, 100_000);
        List<Callable<ResultActions>> all = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            long there = idOf(send(alice, bobEmail, "100"));
            long back = idOf(send(bob, aliceEmail, "100"));
            all.add(() -> reverse(admin, there));
            all.add(() -> reverse(admin, back));
            all.add(() -> send(alice, bobEmail, "100"));
            all.add(() -> send(bob, aliceEmail, "100"));
        }

        assertThat(allAtOnce(all)).extracting(MockHttpServletResponse::getStatus).containsOnly(201);
        assertThat(balance(aliceEmail)).isEqualTo(100_000);
        assertThat(balance(bobEmail)).isEqualTo(100_000);
    }

    // ---------- refusals ----------

    @Test
    void refusesASecondReversal() throws Exception {
        topUp(alice, 1_000);
        long payment = idOf(send(alice, bobEmail, "1000"));
        reverse(admin, payment).andExpect(status().isCreated());
        // Bob could pay for a second one.
        topUp(bob, 5_000);

        assertRefused(admin, payment, 409, "ALREADY_REVERSED",
                "This transfer was already reversed, so nothing more was moved.");
    }

    @Test
    void refusesToReverseAReversal() throws Exception {
        topUp(alice, 1_000);
        long reversal = idOf(reverse(admin, idOf(send(alice, bobEmail, "1000"))));

        assertRefused(admin, reversal, 422, "IS_A_REVERSAL", "This is a reversal, so it can't be reversed.");
    }

    @Test
    void refusesTheAdminsOwnTransfers() throws Exception {
        String message = "You can't reverse your own transfer. Ask another admin.";
        long added = idOf(topUp(admin, 1_000));
        long sent = idOf(send(admin, bobEmail, "500"));
        long received = idOf(send(bob, adminEmail, "100"));

        assertRefused(admin, added, 422, "OWN_TRANSFER", message);
        assertRefused(admin, sent, 422, "OWN_TRANSFER", message);
        assertRefused(admin, received, 422, "OWN_TRANSFER", message);
        reverse(registerAdmin(newEmail()), received).andExpect(status().isCreated());
    }

    @Test
    void refusesWhenTheMoneyIsSpent() throws Exception {
        topUp(alice, 1_000);
        long payment = idOf(send(alice, bobEmail, "1000"));
        send(bob, adminEmail, "1").andExpect(status().isCreated());

        assertRefused(admin, payment, 422, "INSUFFICIENT_BALANCE",
                bobEmail + " doesn't have enough money left, so nothing was moved.");
    }

    @Test
    void refusesWhenTheMoneyIsSpentAndTheWalletIsFrozen() throws Exception {
        topUp(alice, 1_000);
        long payment = idOf(send(alice, bobEmail, "1000"));
        send(bob, adminEmail, "1").andExpect(status().isCreated());
        freeze(bobEmail);

        assertRefused(admin, payment, 422, "INSUFFICIENT_BALANCE",
                bobEmail + " doesn't have enough money left, so nothing was moved.");
    }

    @Test
    void refusesATransferThatDoesntExist() throws Exception {
        assertRefused(admin, Long.MAX_VALUE, 404, "TRANSFER_NOT_FOUND", "This transfer doesn't exist.");
    }

    @Test
    void theDatabaseItselfRefusesAWrongReversal() throws Exception {
        topUp(alice, 2_000);
        long payment = idOf(send(alice, bobEmail, "1000"));
        String insert = """
                insert into transfers (from_wallet_id, to_wallet_id, amount, idempotency_key,
                                       reverses_transfer_id, reversed_by_user_id, reversal_reason)
                select to_wallet_id, from_wallet_id, %s, gen_random_uuid(), id, %s, 'Why' from transfers where id = ?
                """;
        long adminId = userId(adminEmail);

        assertThatThrownBy(() -> db.update(insert.formatted("amount - 1", adminId), payment))
                .hasMessageContaining("transfers_reversal_has_same_amount");
        assertThatThrownBy(() -> db.update(insert.formatted("amount", "null"), payment))
                .hasMessageContaining("transfers_reversal_has_admin");
        assertThatThrownBy(() -> db.update(insert.formatted("amount", adminId).replace("'Why'", "null"), payment))
                .hasMessageContaining("transfers_reversal_has_reason");
        assertThatThrownBy(() -> db.update(insert.formatted("amount", adminId).replace("'Why'", "' '"), payment))
                .hasMessageContaining("transfers_reversal_reason_length");
        reverse(admin, payment).andExpect(status().isCreated());
        assertThatThrownBy(() -> db.update(insert.formatted("amount", adminId), payment))
                .hasMessageContaining("transfers_reverses_transfer_id_key");
    }

    @Test
    void refusesATransferThatIsTooOld() throws Exception {
        topUp(alice, 2_000);
        long old = idOf(send(alice, bobEmail, "1000"));
        long newer = idOf(send(alice, bobEmail, "1000"));
        db.update("update transfers set created_at = now() - interval '30 days 1 minute' where id = ?", old);
        db.update("update transfers set created_at = now() - interval '29 days 23 hours' where id = ?", newer);

        assertRefused(admin, old, 422, "TOO_OLD", "This transfer is more than 30 days old, so it can't be reversed any more.");
        reverse(admin, newer).andExpect(status().isCreated());
    }

    @Test
    void refusesToReverseWithoutAReason() throws Exception {
        topUp(alice, 1_000);
        long payment = idOf(send(alice, bobEmail, "1000"));
        for (String reason : List.of("", "   ")) {
            reverse(admin, payment, reason).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fields.reason").value("Enter a reason."));
        }
        mvc.perform(as(admin, post("/admin/transfers/" + payment + "/reverse"))).andExpect(status().isBadRequest());
        assertThat(reversalsOf(payment)).isZero();
    }

    // ---------- who hears about it ----------

    @Test
    void bothPeopleGetAnEmailAndOnlyTheOneWhoLosesTheMoneyHearsWhy() throws Exception {
        long added = idOf(topUp(alice, 125_000));
        long payment = idOf(send(alice, bobEmail, "125000"));
        reverse(admin, payment, "Reported stolen").andExpect(status().isCreated())
                .andExpect(jsonPath("$.reason").value("Reported stolen"));
        reverse(admin, payment, "Again").andExpect(status().isConflict());

        assertThat(notices(bobEmail)).singleElement().asString().startsWith("A payment to you was reversed: " + aliceEmail
                + " sent you 1,250.00 EGP on ").contains("The reason: Reported stolen").doesNotContain(adminEmail);
        assertThat(notices(aliceEmail)).singleElement().asString().startsWith("Your payment came back: You sent 1,250.00 EGP to "
                + bobEmail + " on ").doesNotContain("stolen").doesNotContain(adminEmail);

        reverse(admin, added, "Test money").andExpect(status().isCreated());
        assertThat(notices(aliceEmail)).hasSize(2).last().asString()
                .startsWith("Money you added was taken back: You added 1,250.00 EGP on ").contains("The reason: Test money");
        mvc.perform(as(admin, get("/admin/transfers").param("email", bobEmail)))
                .andExpect(jsonPath("$.items[0].reason").value("Reported stolen"))
                .andExpect(jsonPath("$.items[1].reason").isEmpty());
        mvc.perform(as(bob, get("/transfers"))).andExpect(content().string(Matchers.not(Matchers.containsString("stolen"))));
    }

    private List<String> notices(String email) {
        return db.queryForList("select subject || ': ' || text from notices where email = ? order by id", String.class, email);
    }

    // ---------- who may do this ----------

    @Test
    void onlyAdminsGetIn() throws Exception {
        topUp(alice, 1_000);
        long payment = idOf(send(alice, bobEmail, "1000"));

        for (var request : List.of(get("/admin/transfers"), post("/admin/transfers/" + payment + "/reverse"),
                get("/admin"), get("/admin/anything/else"))) {
            mvc.perform(request).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
        for (var request : List.of(get("/admin/transfers"), post("/admin/transfers/" + payment + "/reverse"),
                get("/admin"), get("/admin/anything/else"))) {
            mvc.perform(as(alice, request)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(reversalsOf(payment)).isZero();
        assertThat(balance(bobEmail)).isEqualTo(1_000);
    }

    // ---------- lists ----------

    @Test
    void adminsSeeEveryonesTransfersNewestFirst() throws Exception {
        long topUp = idOf(topUp(alice, 2_000));
        long payment = idOf(send(alice, bobEmail, "1500"));
        long reversal = idOf(reverse(admin, payment));

        mvc.perform(as(admin, get("/admin/transfers?size=2"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains((int) reversal, (int) payment)))
                .andExpect(jsonPath("$.items[0].from").value(bobEmail))
                .andExpect(jsonPath("$.items[0].to").value(aliceEmail))
                .andExpect(jsonPath("$.items[0].reversesTransferId").value(payment))
                .andExpect(jsonPath("$.items[0].reversalId").isEmpty())
                .andExpect(jsonPath("$.items[0].admin").value(adminEmail))
                .andExpect(jsonPath("$.items[1].from").value(aliceEmail))
                .andExpect(jsonPath("$.items[1].to").value(bobEmail))
                .andExpect(jsonPath("$.items[1].amount").value(1_500))
                .andExpect(jsonPath("$.items[1].createdAt").isNotEmpty())
                .andExpect(jsonPath("$.items[1].reversesTransferId").isEmpty())
                .andExpect(jsonPath("$.items[1].reversalId").value(reversal))
                .andExpect(jsonPath("$.items[1].admin").isEmpty())
                .andExpect(jsonPath("$.hasMore").value(true));
        mvc.perform(as(admin, get("/admin/transfers?size=2&page=1")))
                .andExpect(jsonPath("$.items[0].id").value(topUp))
                .andExpect(jsonPath("$.items[0].from").isEmpty())
                .andExpect(jsonPath("$.items[0].to").value(aliceEmail));
        mvc.perform(as(admin, get("/admin/transfers?size=1000"))).andExpect(status().isBadRequest());
    }

    @Test
    void anEmailNarrowsTheListToOnePerson() throws Exception {
        String carolEmail = newEmail();
        String carol = register(carolEmail);
        long alices = idOf(topUp(alice, 2_000));
        topUp(carol, 3_000);
        long payment = idOf(send(alice, bobEmail, "1500"));

        mvc.perform(as(admin, get("/admin/transfers").param("email", " " + aliceEmail.toUpperCase() + " ")))
                .andExpect(jsonPath("$.items[*].id", contains((int) payment, (int) alices)))
                .andExpect(jsonPath("$.hasMore").value(false));
        mvc.perform(as(admin, get("/admin/transfers").param("email", bobEmail)))
                .andExpect(jsonPath("$.items[*].id", contains((int) payment)));
        mvc.perform(as(admin, get("/admin/transfers").param("email", newEmail()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
        mvc.perform(as(admin, get("/admin/transfers?size=1").param("email", "")))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void bothPeopleSeeTheReversalButNotWhichAdminMadeIt() throws Exception {
        long added = idOf(topUp(alice, 1_000));
        long payment = idOf(send(alice, bobEmail, "1000"));
        reverse(admin, payment).andExpect(status().isCreated());

        mvc.perform(as(alice, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].kind").value("RECEIVED"))
                .andExpect(jsonPath("$.items[0].counterparty").value(bobEmail))
                .andExpect(jsonPath("$.items[0].reversesTransferId").value(payment))
                .andExpect(jsonPath("$.items[1].id").value(payment))
                .andExpect(jsonPath("$.items[1].kind").value("SENT"))
                .andExpect(jsonPath("$.items[1].reversesTransferId").isEmpty())
                .andExpect(content().string(Matchers.not(Matchers.containsString(adminEmail))));
        mvc.perform(as(bob, get("/transfers"))).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].kind").value("SENT"))
                .andExpect(jsonPath("$.items[0].counterparty").value(aliceEmail))
                .andExpect(jsonPath("$.items[0].reversesTransferId").value(payment))
                .andExpect(content().string(Matchers.not(Matchers.containsString(adminEmail))));

        reverse(admin, added).andExpect(status().isCreated());
        mvc.perform(as(alice, get("/transfers")))
                .andExpect(jsonPath("$.items[0].kind").value("SENT"))
                .andExpect(jsonPath("$.items[0].counterparty").isEmpty())
                .andExpect(jsonPath("$.items[0].reversesTransferId").value(added));
    }

    // ---------- helpers ----------

    /** Refused with this code and message, and nothing at all was written. */
    private void assertRefused(String token, long transferId, int status, String code, String message) throws Exception {
        String everything = """
                select (select count(*) from transfers) || ' ' || (select count(*) from ledger_entries) || ' '
                    || (select string_agg(id || ':' || balance, ',' order by id) from wallets)""";
        String before = db.queryForObject(everything, String.class);
        reverse(token, transferId).andExpect(status().is(status))
                .andExpect(jsonPath("$.code").value(code)).andExpect(jsonPath("$.detail").value(message));
        assertThat(db.queryForObject(everything, String.class)).isEqualTo(before);
    }

    private static long idOf(ResultActions answer) throws Exception {
        String json = answer.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.<Number>read(json, "$.id").longValue();
    }

    private long userId(String email) {
        return db.queryForObject("select id from users where email = ?", Long.class, email);
    }

    private long balance(String email) {
        return db.queryForObject("select balance from wallets where user_id = ?", Long.class, userId(email));
    }

    private long systemBalance() {
        return db.queryForObject("select balance from wallets where type = 'SYSTEM'", Long.class);
    }

    private long reversalsOf(long transferId) {
        return db.queryForObject("select count(*) from transfers where reverses_transfer_id = ?", Long.class, transferId);
    }

    private void freeze(String email) {
        db.update("update wallets set status = 'FROZEN' where user_id = ?", userId(email));
    }

    private boolean isFrozen(String email) {
        return db.queryForObject("select status = 'FROZEN' from wallets where user_id = ?", Boolean.class, userId(email));
    }

    /** Runs each on its own thread, released together. */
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
