ALTER TABLE notification_outbox
    DROP CONSTRAINT ck_outbox_channel,
    ADD CONSTRAINT ck_outbox_channel CHECK (channel IN ('TELEGRAM', 'EMAIL'));

-- Alerts by email, to the account's address.
CREATE TABLE email_alerts (
    user_id    bigint PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    enabled_at timestamptz NOT NULL
);
