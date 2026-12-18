-- Planned work on some of a user's monitors. They are not checked in [starts_at, ends_at),
-- and that time counts neither for nor against their uptime.
CREATE TABLE maintenance_windows (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title      text        NOT NULL,
    starts_at  timestamptz NOT NULL,
    ends_at    timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT ck_maintenance_windows_title CHECK (char_length(title) BETWEEN 1 AND 100),
    -- Equal if it was ended the moment it began.
    CONSTRAINT ck_maintenance_windows_period CHECK (ends_at >= starts_at)
);

CREATE INDEX ix_maintenance_windows_user ON maintenance_windows (user_id);

CREATE TABLE maintenance_window_monitors (
    window_id  bigint NOT NULL REFERENCES maintenance_windows (id) ON DELETE CASCADE,
    monitor_id bigint NOT NULL REFERENCES monitors (id) ON DELETE CASCADE,

    PRIMARY KEY (window_id, monitor_id)
);

CREATE INDEX ix_maintenance_window_monitors_monitor ON maintenance_window_monitors (monitor_id);
