-- One row for each time someone logged in. The login's token carries the id, and stops working once the row is ended.
CREATE TABLE logins (
    id         UUID        PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES users (id),
    -- Such as "Firefox on Windows". No address and no place: the owner doesn't need those to know their own devices.
    device     TEXT        NOT NULL CHECK (char_length(device) <= 60),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    ended_at   TIMESTAMPTZ
);
CREATE INDEX logins_open ON logins (user_id) WHERE ended_at IS NULL;
CREATE INDEX logins_expired ON logins (expires_at);

-- Codes from an authenticator app (RFC 6238), as a second step after the password.
CREATE TABLE two_step (
    user_id      BIGINT      PRIMARY KEY REFERENCES users (id),
    -- Encrypted, so a copy of the database isn't enough to make codes.
    secret       BYTEA       NOT NULL,
    -- Null until the person has shown that their app makes the right codes. Only then is a code asked for.
    confirmed_at TIMESTAMPTZ,
    -- The time step of the last code that was used, so none works twice.
    last_step    BIGINT      NOT NULL
);

-- For someone who lost their phone. Each works once: its row is deleted.
CREATE TABLE recovery_codes (
    code_hash VARCHAR(64) PRIMARY KEY,
    user_id   BIGINT      NOT NULL REFERENCES two_step (user_id) ON DELETE CASCADE
);
CREATE INDEX recovery_codes_user ON recovery_codes (user_id);
