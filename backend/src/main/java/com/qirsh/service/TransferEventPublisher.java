package com.qirsh.service;

import java.util.concurrent.ExecutionException;

import org.apache.kafka.common.KafkaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the events waiting in {@code outbox_events} to Kafka, oldest first. An event is marked published only after
 * Kafka confirms it, so if the API stops in between, it is sent again: readers ignore a transferId they have seen.
 */
public class TransferEventPublisher {

    static final String TOPIC = "qirsh.transfers";

    /**
     * The PostgreSQL advisory lock that lets one copy of the API publish at a time. Locks with two numbers never clash
     * with the locks on emails, which have one.
     */
    static final String ONE_AT_A_TIME = "(13092, 0)";

    /** After this many, other scheduled work gets its turn. The next run is a second later. */
    static final int MOST_PER_RUN = 500;

    private static final Logger log = LoggerFactory.getLogger(TransferEventPublisher.class);

    private enum Result { SENT, NOTHING_WAITING, ANOTHER_COPY_IS_PUBLISHING }

    private record Event(long id, String transferId, String payload) {
    }

    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, String> kafka;
    private boolean failing;

    public TransferEventPublisher(JdbcClient db, PlatformTransactionManager transactions, KafkaTemplate<String, String> kafka) {
        this.db = db;
        this.transaction = new TransactionTemplate(transactions);
        this.kafka = kafka;
    }

    /** Stops at the first failure, so later events don't overtake. Other scheduled work may share this thread. */
    @Scheduled(fixedDelay = 1_000)
    void publishWaiting() {
        try {
            Result result = Result.SENT;
            for (int sent = 0; sent < MOST_PER_RUN && result == Result.SENT; sent++) {
                result = transaction.execute(status -> publishOldest());
                if (failing && result != Result.ANOTHER_COPY_IS_PUBLISHING) {
                    failing = false;
                    log.info("Transfer events are being sent again.");
                }
            }
        } catch (RuntimeException e) {
            boolean shuttingDown = Thread.currentThread().isInterrupted();
            if (!failing && !shuttingDown) {
                failing = true;
                log.warn("Transfer events can't be sent. They wait in the database until a retry works. Cause: {}",
                        describe(e));
            }
        }
    }

    /** One event per transaction. The lock is released at commit, when the mark is visible to the next copy. */
    private Result publishOldest() {
        if (!db.sql("select pg_try_advisory_xact_lock" + ONE_AT_A_TIME).query(Boolean.class).single()) {
            return Result.ANOTHER_COPY_IS_PUBLISHING;
        }
        // Not in one query with the lock: that could miss a mark saved just before we got it, and send the event twice.
        var oldest = db.sql("""
                select id, transfer_id, payload from outbox_events
                where published_at is null order by id limit 1
                """).query(Event.class).optional();
        if (oldest.isEmpty()) {
            return Result.NOTHING_WAITING;
        }
        send(oldest.get());
        db.sql("update outbox_events set published_at = clock_timestamp() where id = ?").param(oldest.get().id()).update();
        return Result.SENT;
    }

    /**
     * Returns once Kafka has confirmed. There is no time limit here, because the ones in application.yml end every
     * attempt. Giving up before Kafka's client does would let this event arrive after a later one.
     */
    private void send(Event event) {
        try {
            kafka.send(TOPIC, event.transferId(), event.payload()).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    /** Only Kafka's own messages are repeated. A database error can quote the row, and with it the event. */
    private static String describe(RuntimeException e) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
        String kind = cause.getClass().getSimpleName();
        return cause instanceof KafkaException ? kind + ": " + cause.getMessage() : kind;
    }
}
