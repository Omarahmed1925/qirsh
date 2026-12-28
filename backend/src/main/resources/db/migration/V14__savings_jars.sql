-- A savings jar is a wallet of its own, so money goes in and out by normal transfers and the books still add up.
ALTER TABLE wallets DROP CONSTRAINT wallets_type_check;
ALTER TABLE wallets ADD CONSTRAINT wallets_type_check CHECK (type IN ('USER', 'SYSTEM', 'JAR'));
ALTER TABLE wallets DROP CONSTRAINT wallets_system_has_no_user;
ALTER TABLE wallets ADD CONSTRAINT wallets_only_a_persons_has_user CHECK ((type = 'USER') = (user_id IS NOT NULL));

CREATE TABLE jars (
    wallet_id       BIGINT      PRIMARY KEY REFERENCES wallets (id),
    owner_wallet_id BIGINT      NOT NULL REFERENCES wallets (id),
    name            TEXT        NOT NULL CHECK (name ~ '\S' AND char_length(name) <= 40),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    -- A closed jar is empty. Its row stays, because old transfers point to it.
    closed_at       TIMESTAMPTZ,

    CONSTRAINT jars_different_wallets CHECK (wallet_id <> owner_wallet_id)
);

-- Two open jars with one name can't be told apart.
CREATE UNIQUE INDEX jars_one_open_per_name ON jars (owner_wallet_id, lower(name)) WHERE closed_at IS NULL;
