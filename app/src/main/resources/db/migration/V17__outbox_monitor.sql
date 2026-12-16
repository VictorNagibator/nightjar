-- Every alert is about a monitor, but not every alert is about an incident.
ALTER TABLE notification_outbox ADD COLUMN monitor_id bigint REFERENCES monitors (id) ON DELETE CASCADE;
UPDATE notification_outbox o SET monitor_id = i.monitor_id FROM incidents i WHERE i.id = o.incident_id;
ALTER TABLE notification_outbox
    ALTER COLUMN monitor_id SET NOT NULL,
    ALTER COLUMN incident_id DROP NOT NULL;

CREATE INDEX ix_outbox_monitor ON notification_outbox (monitor_id);
