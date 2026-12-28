-- The language a person used the app in last, for the emails we send them.
ALTER TABLE users ADD COLUMN language TEXT NOT NULL DEFAULT 'EN' CONSTRAINT users_language CHECK (language IN ('EN', 'AR'));
