-- Why an admin reversed a transfer. Reversals from before this have none, so only new rows are checked.
ALTER TABLE transfers ADD COLUMN reversal_reason TEXT;
ALTER TABLE transfers ADD CONSTRAINT transfers_reversal_has_reason
    CHECK ((reverses_transfer_id IS NULL) = (reversal_reason IS NULL)) NOT VALID;
ALTER TABLE transfers ADD CONSTRAINT transfers_reversal_reason_length
    CHECK (reversal_reason ~ '\S' AND char_length(reversal_reason) <= 500);
