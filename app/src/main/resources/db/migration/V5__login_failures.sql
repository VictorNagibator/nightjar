-- Failed logins per email and per client address, in fixed windows. Keys are hashed, so
-- neither the emails people tried nor their addresses are stored.
CREATE TABLE login_failures (
    key_hash     bytea       PRIMARY KEY,
    failures     integer     NOT NULL,
    window_start timestamptz NOT NULL,

    CONSTRAINT ck_login_failures_count CHECK (failures > 0)
);

CREATE INDEX ix_login_failures_window ON login_failures (window_start);
