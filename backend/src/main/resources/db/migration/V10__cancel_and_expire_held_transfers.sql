-- A sender can cancel a payment that waits, and one that nobody decides about ends by itself. No admin decided these.
ALTER TABLE held_transfers DROP CONSTRAINT held_transfers_status_check;
ALTER TABLE held_transfers ADD CONSTRAINT held_transfers_status_check
    CHECK (status IN ('HELD', 'RELEASED', 'DECLINED', 'CANCELLED', 'EXPIRED'));
ALTER TABLE held_transfers DROP CONSTRAINT held_transfers_decided_has_admin;
ALTER TABLE held_transfers ADD CONSTRAINT held_transfers_decided_has_admin CHECK (
    (status IN ('RELEASED', 'DECLINED')) = (decided_by_user_id IS NOT NULL) AND (status = 'HELD') = (decided_at IS NULL));

-- When the admins got an email that this payment waits.
ALTER TABLE held_transfers ADD COLUMN admins_told_at TIMESTAMPTZ;

-- Emails that tell someone what happened. They are saved together with what they are about, and sent a moment later, so a
-- mail server that is down loses none. Links that open an account never go here. A row is deleted once it is sent.
CREATE TABLE notices (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email       VARCHAR(254) NOT NULL,
    subject     VARCHAR(200) NOT NULL,
    text        TEXT         NOT NULL,
    attempts    INTEGER      NOT NULL DEFAULT 0,
    next_try_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX notices_next_try ON notices (next_try_at, id);
