package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

@IntegrationTest
class SplitTest extends ApiTestSupport {

    String aliceEmail, bobEmail, carolEmail, alice, bob;

    @BeforeEach
    void people() throws Exception {
        aliceEmail = newEmail();
        bobEmail = newEmail();
        carolEmail = newEmail();
        alice = register(aliceEmail);
        bob = register(bobEmail);
        register(carolEmail);
    }

    @Test
    void everyoneIsAskedForTheSameAndTheRestIsYours() throws Exception {
        split(alice, 10_000, "Dinner", bobEmail, carolEmail).andExpect(status().isCreated())
                .andExpect(jsonPath("$.yourShare").value(3_334))
                .andExpect(jsonPath("$.asked", hasSize(2)))
                .andExpect(jsonPath("$.asked[0].counterparty").value(bobEmail))
                .andExpect(jsonPath("$.asked[0].amount").value(3_333))
                .andExpect(jsonPath("$.asked[1].counterparty").value(carolEmail))
                .andExpect(jsonPath("$.asked[1].amount").value(3_333));
        mvc.perform(as(bob, get("/requests"))).andExpect(jsonPath("$.toPay[0].amount").value(3_333))
                .andExpect(jsonPath("$.toPay[0].note").value("Dinner"));
    }

    @Test
    void theSameSplitAgainAsksNobodyTwice() throws Exception {
        split(alice, 9_000, "Taxi", bobEmail, carolEmail).andExpect(status().isCreated());
        split(alice, 9_000, "Taxi", bobEmail, carolEmail).andExpect(status().isCreated()).andExpect(jsonPath("$.asked", hasSize(2)));
        expectAsked(2);
    }

    @Test
    void someoneNamedTwicePaysOneShare() throws Exception {
        split(alice, 10_000, null, bobEmail, " " + bobEmail.toUpperCase()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.asked", hasSize(1))).andExpect(jsonPath("$.asked[0].amount").value(5_000));
    }

    @Test
    void ifOneCantBeAskedNobodyIs() throws Exception {
        String nobody = newEmail();
        refused(split(alice, 10_000, null, bobEmail, nobody).andExpect(jsonPath("$.detail").value(containsString(nobody))),
                404, "RECIPIENT_NOT_FOUND");
        refused(split(alice, 10_000, null, bobEmail, aliceEmail), 422, "SAME_WALLET");
        for (int i = 1; i <= 3; i++) {
            split(alice, 2_000 * i, null, carolEmail).andExpect(status().isCreated());
        }
        refused(split(alice, 10_000, null, bobEmail, carolEmail).andExpect(jsonPath("$.detail").value(containsString(carolEmail))),
                422, "TOO_MANY_OPEN");
        expectAsked(3);
        mvc.perform(as(bob, get("/requests"))).andExpect(jsonPath("$.toPay", hasSize(0)));
        assertThat(db.queryForObject("select count(*) from notices where email = ? and subject like '%asks you%'", Long.class, bobEmail))
                .isZero();
    }

    @Test
    void aSplitCountsAsManyRequests() throws Exception {
        List<String> ten = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ten.add(newEmail());
            register(ten.getLast());
        }
        String[] all = ten.toArray(String[]::new);
        split(alice, 11_000, "One", all).andExpect(status().isCreated());
        split(alice, 11_000, "Two", all).andExpect(status().isCreated());
        refused(split(alice, 11_000, "Three", bobEmail), 429, "TOO_MANY_REQUESTS");
        split(alice, 11_000, "Two", all).andExpect(status().isCreated());
        expectAsked(20);
    }

    @Test
    void refusesWhatCantBeSplit() throws Exception {
        refused(split(alice, 2, null, bobEmail, carolEmail), 422, "AMOUNT_TOO_SMALL");
        split(alice, 3, null, bobEmail, carolEmail).andExpect(status().isCreated()).andExpect(jsonPath("$.yourShare").value(1));
        split(alice, 100, null).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.fromEmails").exists());
        split(alice, 0, null, bobEmail).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.total").exists());
        String[] eleven = new String[11];
        java.util.Arrays.fill(eleven, bobEmail);
        split(alice, 10_000, null, eleven).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.fromEmails").exists());
        mvc.perform(post("/requests/split").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    private ResultActions split(String who, long total, String note, String... from) throws Exception {
        String emails = List.of(from).stream().map(email -> '"' + email + '"').collect(Collectors.joining(","));
        return mvc.perform(as(who, post("/requests/split")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromEmails\":[%s],\"total\":%d,\"note\":%s}".formatted(emails, total, note == null ? null : '"' + note + '"')));
    }

    private void expectAsked(int howMany) throws Exception {
        mvc.perform(as(alice, get("/requests"))).andExpect(jsonPath("$.asked", hasSize(howMany)));
    }

    private static void refused(ResultActions answer, int status, String code) throws Exception {
        answer.andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code));
    }
}
