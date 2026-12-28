package com.qirsh;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.YearMonth;
import java.time.ZoneId;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

@IntegrationTest
class SpendingTest extends ApiTestSupport {

    private static final YearMonth NOW = YearMonth.now(ZoneId.of("Africa/Cairo"));

    @Test
    void showsWhomTheMoneyWentTo() throws Exception {
        String aliceEmail = newEmail();
        String alice = register(aliceEmail);
        topUp(alice, 400_000).andExpect(status().isCreated());
        String[] people = new String[7];
        for (int i = 0; i < 7; i++) {
            people[i] = newEmail();
            register(people[i]);
            send(alice, people[i], String.valueOf(1_000 * (i + 1))).andExpect(status().isCreated());
        }
        send(alice, people[0], "50000").andExpect(status().isCreated());
        spending(alice).andExpect(jsonPath("$.months", hasSize(6)))
                .andExpect(jsonPath("$.months[0].month").value(NOW.toString()))
                .andExpect(jsonPath("$.months[5].month").value(NOW.minusMonths(5).toString()))
                .andExpect(jsonPath("$.months[0].sent").value(78_000)).andExpect(jsonPath("$.months[0].received").value(0))
                .andExpect(jsonPath("$.months[0].people", hasSize(5)))
                .andExpect(jsonPath("$.months[0].people[0].email").value(people[0]))
                .andExpect(jsonPath("$.months[0].people[0].amount").value(51_000))
                .andExpect(jsonPath("$.months[0].people[1].email").value(people[6]))
                .andExpect(jsonPath("$.months[0].toOthers").value(5_000))
                .andExpect(jsonPath("$.months[1].sent").value(0));
    }

    @Test
    void leavesOutWhatIsNotSpending() throws Exception {
        String admin = registerAdmin(newEmail()), aliceEmail = newEmail(), bobEmail = newEmail();
        String alice = register(aliceEmail), bob = register(bobEmail);
        topUp(alice, 100_000).andExpect(status().isCreated());
        long jar = id(mvc.perform(as(alice, post("/jars")).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Trip\"}")));
        mvc.perform(as(alice, post("/jars/" + jar + "/put-in")).contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID()).content("{\"amount\":10000}")).andExpect(status().isOk());
        long wrong = id(send(alice, bobEmail, "20000"));
        reverse(admin, wrong).andExpect(status().isCreated());
        send(alice, bobEmail, "3000").andExpect(status().isCreated());
        spending(alice).andExpect(jsonPath("$.months[0].sent").value(3_000)).andExpect(jsonPath("$.months[0].received").value(0))
                .andExpect(jsonPath("$.months[0].people", hasSize(1)));
        spending(bob).andExpect(jsonPath("$.months[0].sent").value(0)).andExpect(jsonPath("$.months[0].received").value(3_000));
        mvc.perform(get("/spending")).andExpect(status().isUnauthorized());
    }

    private ResultActions spending(String who) throws Exception {
        return mvc.perform(as(who, get("/spending"))).andExpect(status().isOk());
    }

    private static long id(ResultActions answer) throws Exception {
        return ((Number) JsonPath.read(answer.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }
}
