-- What the app tells someone while they were not looking. Each one is written with what it is about, or not at all.
CREATE TABLE notifications (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    wallet_id       BIGINT      NOT NULL REFERENCES wallets (id),
    kind            VARCHAR(20) NOT NULL CHECK (kind IN ('RECEIVED', 'REQUESTED', 'REQUEST_DECLINED', 'PLANNED_SENT',
                        'PLANNED_HELD', 'PLANNED_MISSED', 'HELD_RELEASED', 'HELD_DECLINED', 'HELD_EXPIRED', 'TAKEN_BACK',
                        'CAME_BACK', 'FROZEN', 'UNFROZEN')),
    -- The other person. Null when there is none, as for a freeze or for added money that was taken back.
    other_wallet_id BIGINT      REFERENCES wallets (id),
    amount          BIGINT      CHECK (amount > 0),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    read_at         TIMESTAMPTZ,

    CONSTRAINT notifications_amount_unless_freeze CHECK ((kind IN ('FROZEN', 'UNFROZEN')) = (amount IS NULL))
);

CREATE INDEX notifications_newest ON notifications (wallet_id, id DESC);
CREATE INDEX notifications_unread ON notifications (wallet_id) WHERE read_at IS NULL;
