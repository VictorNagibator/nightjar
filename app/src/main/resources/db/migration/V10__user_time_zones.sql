-- The IANA time zone in which a user's days start: daily statistics, their status
-- pages and their alerts use it. Existing users keep UTC until they change it.
ALTER TABLE users ADD COLUMN time_zone text NOT NULL DEFAULT 'UTC';
