package com.qirsh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import com.jayway.jsonpath.JsonPath;

/** From one place, only 20 different addresses an hour can be sent an email. */
@IntegrationTest
class EmailLimitApiTest extends ApiTestSupport {

    private static final int LIMIT = 20;

    private final String ip = newIp();

    @AfterEach
    void mailWorksAgain() {
        mail.keepEmails();
    }

    @Test
    void refusesThe21stAddressWithAndWithoutAnAccount() throws Exception {
        String known = newEmail(), unknown = newEmail();
        register(known);
        db.update("delete from sent_emails where email = ?", known);
        askFor(LIMIT);
        long rows = rows(), emails = mail.count();

        // Without the seconds left, because a second can pass between the two.
        String toUnknown = assertRefused(unknown).replaceAll("\\d{4}", "");
        String toKnown = assertRefused(known).replaceAll("\\d{4}", "");

        assertThat(toKnown).isEqualTo(toUnknown).contains(
                "Too many emails were asked for from your network. Try again in an hour.");
        assertThat(rows()).isEqualTo(rows);
        assertThat(mail.count()).isEqualTo(emails);
        askForLink(newEmail(), newIp()).andExpect(status().isAccepted());   // another place
    }

    @Test
    void anAddressThatCountsCanBeAskedForAgain() throws Exception {
        String email = askFor(LIMIT).getFirst();
        askForLink(email, ip).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("TOO_MANY_EMAILS"));

        db.update("update sent_emails set sent_at = sent_at - interval '61 seconds' where email = ?", email);
        askForLink(email, ip).andExpect(status().isAccepted());
        assertThat(mail.sentTo(email)).hasSize(2);
        assertRefused(newEmail());
    }

    @Test
    @Timeout(60)
    void requestsAtTheSameTimeCantPassTheLimit() throws Exception {
        askFor(LIMIT - 1);
        int n = 5;
        var start = new CyclicBarrier(n);
        List<Integer> answers = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(n)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit((Callable<Integer>) () -> {
                    start.await();
                    return askForLink(newEmail(), ip).andReturn().getResponse().getStatus();
                }));
            }
            for (var future : futures) {
                answers.add(future.get());
            }
        }
        assertThat(answers).containsExactlyInAnyOrder(202, 429, 429, 429, 429);
    }

    @Test
    void countsAnAddressOnceAndOnlyIfItIsValid() throws Exception {
        String email = askFor(LIMIT - 1).getFirst();
        askForLink(email.toUpperCase(), ip).andExpect(jsonPath("$.code").value("TOO_MANY_EMAILS"));
        for (String invalid : List.of("nope", "", " " + newEmail(), "a@test.example,b@test.example")) {
            askForLink(invalid, ip).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
        askForLink(newEmail(), ip).andExpect(status().isAccepted());
        assertRefused(newEmail());
    }

    @Test
    void anEmailThatFailedCanBeRetriedAtOnceAndCountsOnce() throws Exception {
        String email = newEmail();
        askFor(LIMIT - 2);
        try (var socket = new ServerSocket(0)) {
            mail.sendThrough("127.0.0.1", socket.getLocalPort());
        }
        for (int i = 0; i < 2; i++) {
            askForLink(email, ip).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("EMAIL_NOT_SENT"));
        }
        mail.keepEmails();
        askForLink(email, ip).andExpect(status().isAccepted());
        askForLink(newEmail(), ip).andExpect(status().isAccepted());
        assertRefused(newEmail());
    }

    @Test
    void ipv6AddressesWithTheSameFirst64BitsAreOnePlace() throws Exception {
        String network = "2001:db8:%x:%x:".formatted(System.nanoTime() >> 16 & 0xffff, System.nanoTime() & 0xffff);
        for (int i = 1; i <= LIMIT; i++) {
            askForLink(newEmail(), network + ":" + i).andExpect(status().isAccepted());
        }
        askForLink(newEmail(), network + "a:b:c:d").andExpect(status().isTooManyRequests());
        askForLink(newEmail(), "2001:db9::1").andExpect(status().isAccepted());
    }

    @Test
    void loggingInAndUsingALinkStillWork() throws Exception {
        String link = mail.sentTo(askFor(LIMIT).getFirst()).getLast().token();
        assertRefused(newEmail());

        auth("link", "{\"token\":\"%s\"}".formatted(link), ip).andExpect(status().isOk());
        String email = JsonPath.read(auth("link", "{\"token\":\"%s\"}".formatted(link), ip)
                .andReturn().getResponse().getContentAsString(), "$.email");
        auth("verify", "{\"token\":\"%s\",\"password\":\"%s\"}".formatted(link, PASSWORD), ip)
                .andExpect(status().isOk());
        auth("login", "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD), ip)
                .andExpect(status().isOk());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void theLogHasAWarningWithoutTheEmailOrIpAddress(CapturedOutput output) throws Exception {
        String refused = newEmail();
        List<String> asked = askFor(LIMIT);
        assertRefused(refused);
        assertThat(output.getAll()).containsOnlyOnce("more than 20 addresses")
                .doesNotContain(ip).doesNotContain(refused).doesNotContain(asked);
    }

    /** Asks for links for n new addresses from this test's place. */
    private List<String> askFor(int n) throws Exception {
        List<String> emails = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            emails.add(newEmail());
            askForLink(emails.getLast(), ip).andExpect(status().isAccepted());
        }
        return emails;
    }

    private String assertRefused(String email) throws Exception {
        return askForLink(email, ip).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("TOO_MANY_ADDRESSES"))
                .andReturn().getResponse().getContentAsString();
    }

    private long rows() {
        return db.queryForObject("select count(*) from sent_emails", Long.class);
    }
}
