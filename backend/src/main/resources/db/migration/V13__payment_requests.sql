-- Someone asks someone else for money. No money moves until the payer pays, and that makes a normal transfer.
CREATE TABLE payment_requests (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    requester_wallet_id BIGINT      NOT NULL REFERENCES wallets (id),
    payer_wallet_id     BIGINT      NOT NULL REFERENCES wallets (id),
    amount              BIGINT      NOT NULL CHECK (amount > 0),
    note                TEXT        CHECK (note ~ '\S' AND char_length(note) <= 140),
    status              VARCHAR(20) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PAID', 'DECLINED', 'CANCELLED')),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    ended_at            TIMESTAMPTZ,
    -- The last payment for it that had to wait for a check. If that one ended without moving money, it can be paid again.
    held_transfer_id    BIGINT      CONSTRAINT payment_requests_held_transfer_id_key UNIQUE REFERENCES held_transfers (id),
    transfer_id         BIGINT      CONSTRAINT payment_requests_transfer_id_key UNIQUE,

    CONSTRAINT payment_requests_different_wallets CHECK (requester_wallet_id <> payer_wallet_id),
    CONSTRAINT payment_requests_ended_has_time CHECK ((status = 'PENDING') = (ended_at IS NULL)),
    CONSTRAINT payment_requests_paid_has_transfer CHECK ((status = 'PAID') = (transfer_id IS NOT NULL)),
    CONSTRAINT payment_requests_transfer_has_same_amount
        FOREIGN KEY (transfer_id, amount) REFERENCES transfers (id, amount)
);

CREATE INDEX payment_requests_requester ON payment_requests (requester_wallet_id, id DESC);
CREATE INDEX payment_requests_payer ON payment_requests (payer_wallet_id, id DESC);
