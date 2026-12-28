package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

import tools.jackson.databind.json.JsonMapper;

@IntegrationTest
class NotesAndPeopleTest extends ApiTestSupport {

    @Autowired JsonMapper json;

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
        topUp(alice, 5_000_000);
    }

    @Test
    void bothPeopleSeeTheNoteAndAdminsDont() throws Exception {
        pay(1_000, "  Rent, إيجار ديسمبر 🏠 ", UUID.randomUUID()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.note").value("Rent, إيجار ديسمبر 🏠"));
        for (String person : new String[] { alice, bob }) {
            mvc.perform(as(person, get("/transfers")))
                    .andExpect(jsonPath("$.items[0].note").value("Rent, إيجار ديسمبر 🏠"));
        }
        mvc.perform(as(admin, get("/admin/transfers").param("email", bobEmail))).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(content().string(not(containsString("Rent"))));
    }

    @Test
    void aNoteIsOptional() throws Exception {
        for (String note : new String[] { null, "", "   " }) {
            pay(1_000, note, UUID.randomUUID()).andExpect(status().isCreated()).andExpect(jsonPath("$.note").isEmpty());
        }
        send(alice, bobEmail, "1000").andExpect(status().isCreated()).andExpect(jsonPath("$.note").isEmpty());
    }

    @Test
    void refusesANoteThatIsTooLongOrHasControlCharacters() throws Exception {
        pay(1_000, "🏠".repeat(140), UUID.randomUUID()).andExpect(status().isCreated());
        pay(1_000, "x".repeat(141), UUID.randomUUID()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.note").value("Use at most 140 characters."));
        pay(1_000, "one\ntwo", UUID.randomUUID()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields.note").value("Use plain text, without tabs or line breaks."));
    }

    /** Otherwise someone who changes the note before trying again would pay twice. */
    @Test
    void theSamePaymentWithAnotherNoteIsStillARepeat() throws Exception {
        UUID key = UUID.randomUUID();
        long first = idOf(pay(1_000, "one", key));
        assertThat(idOf(pay(1_000, "two", key).andExpect(jsonPath("$.note").value("one")))).isEqualTo(first);
        assertThat(db.queryForObject("select count(*) from transfers where idempotency_key = ?", Long.class, key)).isOne();
    }

    @Test
    void aHeldPaymentKeepsItsNoteAndAReversalHasNone() throws Exception {
        long held = JsonPath.<Number>read(pay(600_000, "A car", UUID.randomUUID()).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString(), "$.id").longValue();
        mvc.perform(as(alice, get("/transfers/held"))).andExpect(jsonPath("$.items[0].note").value("A car"));
        mvc.perform(as(admin, get("/admin/held-transfers"))).andExpect(content().string(not(containsString("A car"))));
        mvc.perform(as(admin, post("/admin/held-transfers/" + held + "/release"))).andExpect(status().isOk());
        long transfer = db.queryForObject("select transfer_id from held_transfers where id = ?", Long.class, held);
        mvc.perform(as(bob, get("/transfers"))).andExpect(jsonPath("$.items[0].note").value("A car"));
        reverse(admin, transfer).andExpect(status().isCreated());
        mvc.perform(as(bob, get("/transfers"))).andExpect(jsonPath("$.items[0].reversesTransferId").value(transfer))
                .andExpect(jsonPath("$.items[0].note").isEmpty());
    }

    @Test
    void peoplePaidOftenComeMostOftenFirst() throws Exception {
        String carolEmail = newEmail(), daveEmail = newEmail(), erinEmail = newEmail();
        for (String email : new String[] { carolEmail, daveEmail, erinEmail }) {
            register(email);
        }
        mvc.perform(as(alice, get("/transfers/people"))).andExpect(jsonPath("$.emails", hasSize(0)));
        for (String email : new String[] { bobEmail, carolEmail, bobEmail, carolEmail, carolEmail, daveEmail, erinEmail }) {
            idOf(send(alice, email, "100"));
        }
        reverse(admin, idOf(send(alice, daveEmail, "100"))); // so only one to dave counts
        idOf(send(alice, erinEmail, "100"));
        db.update("""
                update transfers set created_at = now() - interval '91 days'
                where to_wallet_id = (select w.id from wallets w join users u on u.id = w.user_id where u.email = ?)
                """, erinEmail);
        mvc.perform(as(alice, get("/transfers/people"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.emails", contains(carolEmail, bobEmail)));
        mvc.perform(as(bob, get("/transfers/people"))).andExpect(jsonPath("$.emails", hasSize(0)));
        mvc.perform(get("/transfers/people")).andExpect(status().isUnauthorized());
    }

    private ResultActions pay(long amount, String note, UUID key) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("toEmail", bobEmail, "amount", amount));
        body.put("note", note);
        return mvc.perform(as(alice, post("/transfers")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private static long idOf(ResultActions answer) throws Exception {
        return JsonPath.<Number>read(answer.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(),
                "$.id").longValue();
    }
}
