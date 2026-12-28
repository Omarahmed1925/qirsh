-- What the sender wrote with a payment. Both people see it, and admins don't.
ALTER TABLE transfers ADD COLUMN note TEXT
    CONSTRAINT transfers_note_length CHECK (note ~ '\S' AND char_length(note) <= 140);
ALTER TABLE held_transfers ADD COLUMN note TEXT
    CONSTRAINT held_transfers_note_length CHECK (note ~ '\S' AND char_length(note) <= 140);
