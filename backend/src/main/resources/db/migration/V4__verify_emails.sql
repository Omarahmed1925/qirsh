-- Null until the person who reads this inbox has used an emailed link. Every account that existed before
-- this migration starts out null, because nobody checked its address.
ALTER TABLE users ADD COLUMN email_verified_at TIMESTAMPTZ;

-- One row per email sent. It holds the links, and it is what the limit on emails per address counts.
CREATE TABLE sent_emails (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email      VARCHAR(254) NOT NULL,
    -- SHA-256 of the link's token, in hex. The token itself is only in the email. Null when the email had no
    -- link, because the address already had a verified account.
    token_hash VARCHAR(64)  CONSTRAINT sent_emails_token_hash_key UNIQUE,
    sent_at    TIMESTAMPTZ  NOT NULL
);

CREATE INDEX sent_emails_email ON sent_emails (email, sent_at DESC);
