CREATE TABLE transfers (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    from_wallet_id  BIGINT      NOT NULL REFERENCES wallets (id),
    to_wallet_id    BIGINT      NOT NULL REFERENCES wallets (id),
    amount          BIGINT      NOT NULL CHECK (amount > 0),
    -- A transfer that fails is rolled back and leaves no row, so COMPLETED is the only status in phase 1.
    status          VARCHAR(20) NOT NULL DEFAULT 'COMPLETED' CHECK (status IN ('COMPLETED')),
    -- Chosen by the client. The same request sent twice can only move the money once.
    idempotency_key UUID        NOT NULL CONSTRAINT transfers_idempotency_key_key UNIQUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT transfers_different_wallets CHECK (from_wallet_id <> to_wallet_id),
    -- Not needed for lookups: it is the target of the ledger's (transfer_id, amount) foreign key.
    CONSTRAINT transfers_id_amount_key UNIQUE (id, amount)
);

CREATE INDEX transfers_from_wallet ON transfers (from_wallet_id, id DESC);
CREATE INDEX transfers_to_wallet   ON transfers (to_wallet_id, id DESC);

CREATE TABLE ledger_entries (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    transfer_id BIGINT      NOT NULL,
    wallet_id   BIGINT      NOT NULL REFERENCES wallets (id),
    direction   VARCHAR(6)  NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount      BIGINT      NOT NULL CHECK (amount > 0),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),

    -- Both entries must carry exactly the transfer's amount, so a debit always equals its credit.
    CONSTRAINT ledger_amount_matches_transfer
        FOREIGN KEY (transfer_id, amount) REFERENCES transfers (id, amount),
    -- At most one debit and one credit per transfer.
    CONSTRAINT ledger_one_entry_per_side UNIQUE (transfer_id, direction)
);

CREATE INDEX ledger_entries_wallet ON ledger_entries (wallet_id, id DESC);

-- History can't be rewritten. To undo a transfer, make a new one the other way.
CREATE FUNCTION forbid_ledger_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is append-only: % is not allowed', TG_OP;
END;
$$;

CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_ledger_change();
