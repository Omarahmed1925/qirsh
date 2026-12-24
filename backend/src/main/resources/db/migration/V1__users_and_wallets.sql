CREATE TABLE users (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email         VARCHAR(254) NOT NULL CONSTRAINT users_email_key UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(20)  NOT NULL DEFAULT 'USER'   CHECK (role IN ('USER', 'ADMIN')),
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    -- Emails are stored lower-cased, so Omar@x.com and omar@x.com can't become two accounts.
    CONSTRAINT users_email_lowercase CHECK (email = lower(email))
);

-- All amounts are whole piasters (1 EGP = 100 piasters). There are no decimals anywhere.
CREATE TABLE wallets (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    BIGINT      CONSTRAINT wallets_user_id_key UNIQUE REFERENCES users (id),
    type       VARCHAR(20) NOT NULL DEFAULT 'USER'   CHECK (type IN ('USER', 'SYSTEM')),
    currency   VARCHAR(3)  NOT NULL DEFAULT 'EGP'    CHECK (currency ~ '^[A-Z]{3}$'),
    balance    BIGINT      NOT NULL DEFAULT 0,
    status     VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT wallets_system_has_no_user CHECK ((type = 'SYSTEM') = (user_id IS NULL)),
    -- The last line of defence: even a bug in the service can't push a user below zero.
    -- The system wallet does go negative. Its balance is minus all the money ever issued.
    CONSTRAINT wallets_user_balance_not_negative CHECK (type = 'SYSTEM' OR balance >= 0)
);

-- One system wallet per currency.
CREATE UNIQUE INDEX wallets_one_system_per_currency ON wallets (currency) WHERE type = 'SYSTEM';
