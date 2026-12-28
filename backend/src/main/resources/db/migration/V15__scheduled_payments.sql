-- Payments that someone plans ahead. Each one makes a normal payment on its day.
CREATE TABLE scheduled_payments (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    from_wallet_id BIGINT      NOT NULL REFERENCES wallets (id),
    to_wallet_id   BIGINT      NOT NULL REFERENCES wallets (id),
    amount         BIGINT      NOT NULL CHECK (amount > 0),
    note           TEXT        CHECK (note ~ '\S' AND char_length(note) <= 140),
    repeats        VARCHAR(20) NOT NULL CHECK (repeats IN ('ONCE', 'WEEKLY', 'MONTHLY')),
    -- Later days are counted from this one, so a payment on the 31st goes back to the 31st after a short month.
    starts_on      DATE        NOT NULL,
    -- The next day it is paid, in Cairo. Null once it has ended or was stopped.
    next_on        DATE,
    -- The last day it couldn't be paid.
    last_missed_on DATE,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT scheduled_payments_different_wallets CHECK (from_wallet_id <> to_wallet_id),
    CONSTRAINT scheduled_payments_next_is_not_before_start CHECK (next_on >= starts_on)
);

CREATE INDEX scheduled_payments_due ON scheduled_payments (next_on) WHERE next_on IS NOT NULL;
CREATE INDEX scheduled_payments_sender ON scheduled_payments (from_wallet_id) WHERE next_on IS NOT NULL;
