-- The TLS certificate that the latest answer of the site depended on, and the warning
-- about its expiry already sent: 14 or 3 days ahead.
ALTER TABLE monitors
    ADD COLUMN certificate_host        text,
    ADD COLUMN certificate_expires_at  timestamptz,
    ADD COLUMN certificate_warned_days integer,
    ADD CONSTRAINT ck_monitors_certificate
        CHECK ((certificate_host IS NULL) = (certificate_expires_at IS NULL)
            AND (certificate_warned_days IS NULL OR certificate_expires_at IS NOT NULL));

ALTER TABLE notification_outbox
    DROP CONSTRAINT ck_outbox_type,
    ADD CONSTRAINT ck_outbox_type CHECK (type IN ('DOWN', 'RECOVERED', 'CERTIFICATE'));
