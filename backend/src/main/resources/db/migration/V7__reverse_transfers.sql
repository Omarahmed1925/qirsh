-- A reversal is a transfer that moves the money of an earlier one back. It is linked to that transfer, and to the admin
-- who made it. Both are null for a normal transfer.
ALTER TABLE transfers
    -- Unique, so a transfer can be reversed only once, whatever the code does.
    ADD COLUMN reverses_transfer_id BIGINT CONSTRAINT transfers_reverses_transfer_id_key UNIQUE,
    ADD COLUMN reversed_by_user_id  BIGINT REFERENCES users (id),
    ADD CONSTRAINT transfers_reversal_has_admin
        CHECK ((reverses_transfer_id IS NULL) = (reversed_by_user_id IS NULL)),
    -- Always the full amount.
    ADD CONSTRAINT transfers_reversal_has_same_amount
        FOREIGN KEY (reverses_transfer_id, amount) REFERENCES transfers (id, amount);
