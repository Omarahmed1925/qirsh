package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import com.qirsh.IntegrationTest;

/** With a real Kafka. The only class that starts one. */
@Testcontainers
@IntegrationTest
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class TransferEventPublisherTest extends TransferEventsTestSupport {

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:4.4.0")
            .withCreateContainerCmdModifier(c -> c.getHostConfig().withMemory(512L * 1024 * 1024));

    @DynamicPropertySource
    static void kafka(DynamicPropertyRegistry properties) {
        properties.add("KAFKA_SERVERS", KAFKA::getBootstrapServers);
    }

    @Autowired JdbcClient jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ProducerFactory<?, ?> producers;
    @Autowired DataSource dataSource;

    /** The first event of all also creates the topic, which takes longer than any later one. */
    @BeforeEach
    void theTopicExists() {
        topUp(emptyWallet(), 1);
        awaitNothingWaiting(30);
    }

    @Test
    void aTransferIsOnTheTopicWithinSecondsAndOnlyOnce() throws Exception {
        long alice = walletWith(10_000);
        long transfer = send(alice, emptyWallet(), 2_550).getId();

        await().atMost(Duration.ofSeconds(5)).until(() -> isPublished(transfer));
        Thread.sleep(3_000);   // two or three more runs

        assertThat(sentFor(List.of(transfer))).singleElement().satisfies(event -> {
            assertThat(event.key()).isEqualTo(String.valueOf(transfer));
            assertThat(event.value()).isEqualTo(payload(transfer)).contains("\"amount\":2550,");
        });
    }

    @Test
    @Timeout(120)
    void eventsThatWaitedArriveInTheOrderTheyWereWritten() throws Exception {
        List<Long> written = writeWhilePaused(250);

        awaitNothingWaiting(60);

        assertThat(sentFor(written)).extracting(event -> Long.valueOf(event.key())).containsExactlyElementsOf(written);
    }

    /** With the API's own publisher, that makes three. */
    @Test
    @Timeout(120)
    void publishersAtTheSameTimeSendEachEventOnceAndInOrder() throws Exception {
        List<Long> written;
        var otherProducers = List.of(anotherProducer(), anotherProducer());
        try (var pool = Executors.newFixedThreadPool(2)) {
            try (Connection paused = pausePublishing()) {
                written = write(250);
                for (var producer : otherProducers) {
                    var publisher = new TransferEventPublisher(jdbc, transactions, new KafkaTemplate<>(producer));
                    pool.submit(() -> {
                        while (waiting() > 0) {
                            publisher.publishWaiting();
                        }
                    });
                }
            }
            awaitNothingWaiting(60);
        } finally {
            // Otherwise their threads outlive this class, and keep connecting and logging while later ones run.
            otherProducers.forEach(DefaultKafkaProducerFactory::destroy);
        }

        assertThat(sentFor(written)).extracting(event -> Long.valueOf(event.key())).containsExactlyElementsOf(written);
    }

    /** A trigger that refuses the mark leaves the same state as an API that stops just before saving it. */
    @Test
    void anEventThatWasSentButNotMarkedIsSentAgain(CapturedOutput output) {
        db.execute("""
                create function refuse_mark() returns trigger language plpgsql as
                $$ begin raise exception 'stopped before the mark'; end $$""");
        db.execute("create trigger refuse_mark before update on outbox_events for each row execute function refuse_mark()");
        long transfer;
        try {
            transfer = topUp(emptyWallet(), 700).getId();
            await().atMost(Duration.ofSeconds(20)).until(() -> !sentFor(List.of(transfer)).isEmpty());
            assertThat(isPublished(transfer)).isFalse();
        } finally {
            db.execute("drop trigger refuse_mark on outbox_events");
            db.execute("drop function refuse_mark()");
        }
        int sentBefore = sentFor(List.of(transfer)).size();

        await().atMost(Duration.ofSeconds(10)).until(() -> isPublished(transfer));

        assertThat(sentFor(List.of(transfer))).hasSizeGreaterThan(sentBefore)
                .allSatisfy(event -> assertThat(event.value()).isEqualTo(payload(transfer)));
        assertThat(output.getOut()).doesNotContain("TRANSFER_COMPLETED");
    }

    /** Pausing the container is an outage in the middle of everything: connections stay open but nothing answers. */
    @Test
    @Timeout(120)
    void afterAnOutageEverythingArrivesInOrderAndTheLogSaysSo(CapturedOutput output) {
        int alreadyLogged = output.getOut().length();
        Supplier<String> log = () -> output.getOut().substring(alreadyLogged);
        List<Long> written;
        KAFKA.getDockerClient().pauseContainerCmd(KAFKA.getContainerId()).exec();
        try {
            written = write(5);
            await().atMost(Duration.ofSeconds(30)).until(() -> log.get().contains("Transfer events can't be sent"));
            assertThat(written).noneMatch(this::isPublished);
        } finally {
            KAFKA.getDockerClient().unpauseContainerCmd(KAFKA.getContainerId()).exec();
        }
        awaitNothingWaiting(60);

        // An attempt that gave up may still have arrived, so repeats are allowed. A new order isn't.
        assertThat(sentFor(written).stream().map(event -> Long.valueOf(event.key())).distinct())
                .containsExactlyElementsOf(written);
        await().atMost(Duration.ofSeconds(5)).until(() -> log.get().contains("Transfer events are being sent again"));
        assertThat(log.get().lines().filter(line -> line.contains("Transfer events "))).hasSize(2);
    }

    // ---------- helpers ----------

    private List<Long> writeWhilePaused(int n) throws SQLException {
        try (Connection paused = pausePublishing()) {
            return write(n);
        }
    }

    /** Holds the lock that lets one publisher work at a time, until the connection is closed. */
    private Connection pausePublishing() throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        connection.createStatement()
                .execute("select pg_advisory_xact_lock" + TransferEventPublisher.ONE_AT_A_TIME);
        return connection;
    }

    private List<Long> write(int n) {
        long before = lastOutboxId();
        long wallet = emptyWallet();
        for (int i = 1; i <= n; i++) {
            topUp(wallet, i);
        }
        return transfersAfter(before);
    }

    private void awaitNothingWaiting(int seconds) {
        await().atMost(Duration.ofSeconds(seconds)).until(() -> waiting() == 0);
    }

    private DefaultKafkaProducerFactory<String, String> anotherProducer() {
        return new DefaultKafkaProducerFactory<>(producers.getConfigurationProperties());
    }

    /** Everything on the topic for these transfers, in the order Kafka has it. */
    private static List<ConsumerRecord<String, String>> sentFor(Collection<Long> transferIds) {
        var wanted = new HashSet<>(transferIds);
        var partition = new TopicPartition(TransferEventPublisher.TOPIC, 0);
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (var consumer = new KafkaConsumer<>(
                Map.of(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
                new StringDeserializer(), new StringDeserializer())) {
            assertThat(consumer.partitionsFor(partition.topic())).hasSize(1);
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            long end = consumer.endOffsets(List.of(partition)).get(partition);
            while (consumer.position(partition) < end) {
                consumer.poll(Duration.ofMillis(200)).forEach(event -> {
                    if (wanted.contains(Long.valueOf(event.key()))) {
                        found.add(event);
                    }
                });
            }
        }
        return found;
    }
}
