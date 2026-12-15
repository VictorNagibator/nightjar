-- Each channel gets its own queue in the outbox: one row per alert and channel.
ALTER TABLE notification_outbox ADD COLUMN channel text NOT NULL DEFAULT 'TELEGRAM';
ALTER TABLE notification_outbox ALTER COLUMN channel DROP DEFAULT;
ALTER TABLE notification_outbox
    DROP CONSTRAINT uq_outbox_incident_type,
    ADD CONSTRAINT uq_outbox_incident_type_channel UNIQUE (incident_id, type, channel),
    ADD CONSTRAINT ck_outbox_channel CHECK (channel IN ('TELEGRAM'));
