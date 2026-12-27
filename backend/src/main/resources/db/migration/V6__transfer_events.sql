-- One event per transfer, written in the transaction that moves the money and sent to Kafka afterwards.
-- Transfers made before this table existed get no event.
CREATE TABLE outbox_events (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id  BIGINT      NOT NULL CONSTRAINT outbox_events_one_per_transfer UNIQUE REFERENCES transfers (id),
    -- The JSON exactly as it is sent. JSONB would reorder it.
    payload      TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- Null while the event waits. Set only after Kafka has confirmed it.
    published_at TIMESTAMPTZ
);

CREATE INDEX outbox_events_waiting ON outbox_events (id) WHERE published_at IS NULL;
