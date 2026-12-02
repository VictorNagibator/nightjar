-- When the current streak of failures began; null while checks succeed.
ALTER TABLE monitors ADD COLUMN failing_since timestamptz;

CREATE TABLE incidents (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    monitor_id  bigint      NOT NULL REFERENCES monitors (id) ON DELETE CASCADE,
    started_at  timestamptz NOT NULL,
    resolved_at timestamptz,
    resolution  text,
    cause       text        NOT NULL,

    -- CANCELLED: the monitor was paused or pointed elsewhere before it recovered.
    CONSTRAINT ck_incidents_resolution CHECK (resolution IN ('RECOVERED', 'CANCELLED')),
    CONSTRAINT ck_incidents_resolved CHECK ((resolved_at IS NULL) = (resolution IS NULL)),
    CONSTRAINT ck_incidents_period CHECK (resolved_at >= started_at)
);

CREATE INDEX ix_incidents_history ON incidents (monitor_id, id DESC);
CREATE UNIQUE INDEX uq_incidents_open ON incidents (monitor_id) WHERE resolved_at IS NULL;
