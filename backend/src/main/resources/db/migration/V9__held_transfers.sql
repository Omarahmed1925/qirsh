-- Payments that look unusual wait here until an admin decides. A row in transfers keeps meaning that money moved: releasing
-- one makes a normal transfer, and declining one makes none.
CREATE TABLE held_transfers (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    from_wallet_id     BIGINT      NOT NULL REFERENCES wallets (id),
    to_wallet_id       BIGINT      NOT NULL REFERENCES wallets (id),
    amount             BIGINT      NOT NULL CHECK (amount > 0),
    -- Chosen by the client, as in transfers. The same request sent twice is held once.
    idempotency_key    UUID        NOT NULL CONSTRAINT held_transfers_idempotency_key_key UNIQUE,
    -- Why it waits: a large amount to someone new, or a large total in 24 hours.
    new_recipient      BOOLEAN     NOT NULL,
    daily_total        BOOLEAN     NOT NULL,
    status             VARCHAR(20) NOT NULL DEFAULT 'HELD' CHECK (status IN ('HELD', 'RELEASED', 'DECLINED')),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_by_user_id BIGINT      REFERENCES users (id),
    decided_at         TIMESTAMPTZ,
    -- The transfer that was made on release. Unique, so one transfer can't stand for two payments.
    transfer_id        BIGINT      CONSTRAINT held_transfers_transfer_id_key UNIQUE,

    CONSTRAINT held_transfers_different_wallets CHECK (from_wallet_id <> to_wallet_id),
    CONSTRAINT held_transfers_has_reason CHECK (new_recipient OR daily_total),
    CONSTRAINT held_transfers_decided_has_admin CHECK (
        (status = 'HELD') = (decided_by_user_id IS NULL) AND (status = 'HELD') = (decided_at IS NULL)),
    CONSTRAINT held_transfers_released_has_transfer CHECK ((status = 'RELEASED') = (transfer_id IS NOT NULL)),
    CONSTRAINT held_transfers_transfer_has_same_amount
        FOREIGN KEY (transfer_id, amount) REFERENCES transfers (id, amount)
);

CREATE INDEX held_transfers_waiting ON held_transfers (id) WHERE status = 'HELD';
CREATE INDEX held_transfers_from_wallet ON held_transfers (from_wallet_id, id DESC);

-- For what someone sent in the last 24 hours. It is added up for every payment, while both wallets are locked.
CREATE INDEX transfers_from_wallet_time ON transfers (from_wallet_id, created_at);
