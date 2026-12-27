package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

/** Kafka is configured but can't be reached. The time limits are the real ones, from application.yml. */
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
@TestMethodOrder(OrderAnnotation.class)
abstract class KafkaUnavailableTestSupport extends TransferEventsTestSupport {

    @Autowired MockMvc mvc;
    @MockitoSpyBean(name = "kafkaTemplate") KafkaTemplate<?, ?> kafka;

    /** Runs first, because the one warning comes with the first failure after the API starts. */
    @Test
    @Order(1)
    void repeatedFailuresAreLoggedOnce(CapturedOutput output) {
        topUp(emptyWallet(), 100);
        int before = attempts();
        long start = System.nanoTime();
        awaitAttempts(before + 4);

        // Four starts, so at least three attempts have given up, with a second of rest after each.
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4 * 11));
        // Everything logged since before the API started.
        assertThat(output.getAll().lines().filter(line -> line.contains("Transfer events can't be sent"))).hasSize(1)
                .allMatch(line -> line.contains("WARN"));
        assertThat(output.getAll()).doesNotContain("TRANSFER_COMPLETED", "fromWalletId", "org.apache.kafka", "o.a.k.");
    }

    @Test
    void theApiStartsAndIsHealthy() throws Exception {
        topUp(emptyWallet(), 100);
        awaitAttempts(1);

        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void moneyStillMovesWhileThePublisherWaits() {
        long alice = walletWith(10_000);
        long bob = emptyWallet();
        long before = lastOutboxId();
        awaitAttempts(1);

        // For longer than one attempt takes, so transfers are made at every point of it.
        int sent = 0;
        for (long end = System.nanoTime() + Duration.ofSeconds(11).toNanos(); System.nanoTime() < end; sent++) {
            long start = System.nanoTime();
            send(alice, bob, 1);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
            sleep(100);
        }

        assertThat(balance(bob)).isEqualTo(sent);
        assertThat(transfersAfter(before)).hasSize(sent).noneMatch(this::isPublished);
    }

    private void awaitAttempts(int n) {
        await().atMost(Duration.ofSeconds(60)).until(() -> attempts() >= n);
    }

    private int attempts() {
        return (int) mockingDetails(kafka).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("send")).count();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
