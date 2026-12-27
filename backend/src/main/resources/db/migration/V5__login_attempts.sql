-- Counts wrong passwords, so nobody can guess at full speed. There is a row for emails without an account too.
CREATE TABLE login_attempts (
    -- SHA-256 of the email, in hex. People type anything into that field, at any length, so it isn't kept.
    email_hash      VARCHAR(64) PRIMARY KEY,
    wrong_passwords INTEGER     NOT NULL,
    last_wrong_at   TIMESTAMPTZ NOT NULL
);
