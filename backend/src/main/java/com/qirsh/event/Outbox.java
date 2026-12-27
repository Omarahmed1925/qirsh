package com.qirsh.event;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.qirsh.transfer.Transfer;

import tools.jackson.databind.json.JsonMapper;

/**
 * Events waiting to be sent, kept next to the money. Sending to Kafka from the transfer itself would lose events when
 * Kafka is down, or announce transfers that were rolled back.
 */
@Component
public class Outbox {

    /** What other programs read, so a change here can break them. */
    private record TransferCompleted(String type, long transferId, long fromWalletId, long toWalletId, long amount,
            String currency, Instant completedAt) {
    }

    private final JdbcClient db;
    private final JsonMapper json;

    Outbox(JdbcClient db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Joins the transaction that moves the money, and refuses to run without one: both are saved, or neither is. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void transferCompleted(Transfer transfer) {
        var event = new TransferCompleted("TRANSFER_COMPLETED", transfer.getId(), transfer.getFrom().getId(),
                transfer.getTo().getId(), transfer.getAmount(), transfer.getFrom().getCurrency(),
                asSaved(transfer.getCreatedAt()));
        db.sql("insert into outbox_events (transfer_id, payload) values (?, ?)")
                .params(transfer.getId(), json.writeValueAsString(event))
                .update();
    }

    /** PostgreSQL keeps microseconds and rounds the rest. The event must hold the same time as the transfer's row. */
    private static Instant asSaved(Instant time) {
        return time.plusNanos(500).truncatedTo(ChronoUnit.MICROS);
    }
}
