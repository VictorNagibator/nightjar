-- The certificate that the last warning was about. Servers behind one address may present
-- different ones in turn, so it is not always the latest one seen. No constraint ties
-- these to certificate_warned_days: an instance not upgraded yet sets only the latter.
ALTER TABLE monitors
    ADD COLUMN certificate_warned_host       text,
    ADD COLUMN certificate_warned_expires_at timestamptz;

UPDATE monitors
SET certificate_warned_host = certificate_host, certificate_warned_expires_at = certificate_expires_at
WHERE certificate_warned_days IS NOT NULL;
