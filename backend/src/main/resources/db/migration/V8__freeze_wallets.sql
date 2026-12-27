-- Who froze or unfroze a wallet, when and why. The current state is in wallets.status. Both are written in one transaction.
CREATE TABLE wallet_status_changes (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    wallet_id     BIGINT       NOT NULL REFERENCES wallets (id),
    -- What the wallet became.
    status        VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'FROZEN')),
    -- Only admins may see it.
    reason        VARCHAR(500) NOT NULL CONSTRAINT wallet_status_changes_reason_not_blank CHECK (reason ~ '\S'),
    admin_user_id BIGINT       NOT NULL REFERENCES users (id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX wallet_status_changes_wallet ON wallet_status_changes (wallet_id, id DESC);

-- History can't be rewritten, not even to correct a reason.
CREATE FUNCTION forbid_wallet_status_change_edit() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'wallet_status_changes is append-only: % is not allowed', TG_OP;
END;
$$;

CREATE TRIGGER wallet_status_changes_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON wallet_status_changes
    FOR EACH STATEMENT EXECUTE FUNCTION forbid_wallet_status_change_edit();
