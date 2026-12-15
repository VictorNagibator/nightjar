ALTER TABLE notification_outbox
    DROP CONSTRAINT ck_outbox_channel,
    ADD CONSTRAINT ck_outbox_channel CHECK (channel IN ('TELEGRAM', 'EMAIL', 'WEBHOOK'));

-- One webhook per user. The secret signs each request; it must be kept in the clear to
-- do so, and is shown to its owner.
CREATE TABLE webhooks (
    user_id    bigint PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    url        text        NOT NULL,
    secret     text        NOT NULL,
    created_at timestamptz NOT NULL,

    CONSTRAINT ck_webhooks_url CHECK (length(url) <= 2048)
);
