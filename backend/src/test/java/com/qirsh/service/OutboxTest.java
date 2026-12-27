package com.qirsh.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.qirsh.IntegrationTest;
import com.qirsh.exception.ApiException;
import com.qirsh.model.Transfer;

/** What is written to the database when money moves. Kafka is off here, as it is unless KAFKA_SERVERS is set. */
@IntegrationTest
class OutboxTest extends TransferEventsTestSupport {

    @Autowired JdbcClient jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ApplicationContext context;
    @Autowired Environment environment;

    @Test
    void aTransferAndATopUpEachLeaveOneWaitingEvent() {
        long alice = emptyWallet();
        long bob = emptyWallet();
        long before = lastOutboxId();

        Transfer topUp = topUp(alice, 20_000);
        Transfer transfer = send(alice, bob, 15_000);

        assertThat(transfersAfter(before)).containsExactly(topUp.getId(), transfer.getId());
        assertEvent(topUp.getId(), systemWallet(), alice, 20_000);
        assertEvent(transfer.getId(), alice, bob, 15_000);
    }

    /** Compared as text, so a field too many, too few or under another name fails too. */
    private void assertEvent(long transferId, long from, long to, long amount) {
        var completedAt = db.queryForObject("select created_at from transfers where id = ?", OffsetDateTime.class,
                transferId).toInstant();
        assertThat(payload(transferId)).isEqualTo("""
                {"type":"TRANSFER_COMPLETED","transferId":%d,"fromWalletId":%d,"toWalletId":%d,"amount":%d,\
                "currency":"EGP","completedAt":"%s"}""".formatted(transferId, from, to, amount, completedAt));
        assertThat(isPublished(transferId)).isFalse();
    }

    @Test
    void aRefusedTransferLeavesNoEvent() {
        long alice = walletWith(1_000);
        long bob = emptyWallet();
        long before = count("outbox_events");

        assertThatThrownBy(() -> send(alice, bob, 1_001)).isInstanceOf(ApiException.class);

        assertThat(count("outbox_events")).isEqualTo(before);
    }

    @Test
    void aRollbackAfterTheTransferTakesTheEventWithIt() {
        long alice = walletWith(1_000);
        long bob = emptyWallet();
        var tables = List.of("transfers", "ledger_entries", "outbox_events");
        var before = tables.stream().map(this::count).toList();

        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            Transfer transfer = send(alice, bob, 400);
            assertThat(payload(transfer.getId())).as("written before the rollback").isNotNull();
            throw new IllegalStateException("something failed after the transfer");
        })).hasMessage("something failed after the transfer");

        assertThat(tables.stream().map(this::count).toList()).isEqualTo(before);
        assertThat(balance(alice)).isEqualTo(1_000);
        assertThat(balance(bob)).isZero();
    }

    @Test
    @Timeout(60)
    void theSameRequestSentManyTimesLeavesOneEvent() throws Exception {
        long alice = walletWith(1_000);
        long bob = emptyWallet();
        long before = lastOutboxId();
        long transfers = count("transfers");
        UUID key = UUID.randomUUID();

        var results = allAtOnce(20, () -> service.transfer(alice, bob, 400, key));

        assertThat(results).hasSize(20).allMatch(Transfer.class::isInstance);
        assertThat(count("transfers")).isEqualTo(transfers + 1);
        assertThat(transfersAfter(before)).containsExactly(((Transfer) results.getFirst()).getId());
    }

    @Test
    @Timeout(60)
    void onlyTheTransfersThatWentThroughLeaveAnEvent() throws Exception {
        long alice = walletWith(5_000);
        long bob = emptyWallet();
        long before = lastOutboxId();

        var results = allAtOnce(100, () -> send(alice, bob, 100));

        var completed = results.stream().filter(Transfer.class::isInstance).map(r -> ((Transfer) r).getId()).toList();
        assertThat(completed).hasSize(50);
        assertThat(transfersAfter(before)).containsExactlyInAnyOrderElementsOf(completed);
        assertThat(balance(alice)).isZero();
    }

    @Test
    void theDatabaseItselfRefusesASecondEventForATransfer() {
        long transfer = topUp(emptyWallet(), 100).getId();

        assertThatThrownBy(() -> db.update("insert into outbox_events (transfer_id, payload) values (?, '{}')", transfer))
                .hasMessageContaining("outbox_events_one_per_transfer");
    }

    @Test
    void withoutKafkaServersNothingPublishes() throws Exception {
        assertThat(environment.getProperty("spring.kafka.bootstrap-servers")).as("set, but empty").isEmpty();
        assertThat(context.getBeansOfType(TransferEventPublisher.class)).isEmpty();

        long transfer = topUp(emptyWallet(), 100).getId();
        Thread.sleep(3_000);   // a publisher would have tried by now

        assertThat(isPublished(transfer)).isFalse();
        // Every Kafka client has a thread of its own, whose name starts with "kafka-".
        assertThat(Thread.getAllStackTraces().keySet()).extracting(Thread::getName)
                .noneMatch(name -> name.startsWith("kafka-"));
    }

    /** Otherwise a long backlog would keep other scheduled work waiting. Only Kafka is replaced here. */
    @Test
    void oneRunSendsALimitedNumberOfEvents() {
        KafkaTemplate<String, String> kafka = mock();
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(null));
        var publisher = new TransferEventPublisher(jdbc, transactions, kafka);
        long wallet = emptyWallet();
        while (waiting() < TransferEventPublisher.MOST_PER_RUN + 1) {
            topUp(wallet, 1);
        }
        long before = waiting();

        publisher.publishWaiting();

        assertThat(waiting()).isEqualTo(before - TransferEventPublisher.MOST_PER_RUN);
    }

    /** Runs the task on n threads released together. Returns each result, or the exception it threw. */
    private static List<Object> allAtOnce(int n, Supplier<Object> task) throws Exception {
        try (var pool = Executors.newFixedThreadPool(n)) {
            var ready = new CountDownLatch(n);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    ready.await();
                    try {
                        return task.get();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            List<Object> results = new ArrayList<>();
            for (var future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }
}
