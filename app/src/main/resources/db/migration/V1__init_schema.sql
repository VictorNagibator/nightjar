CREATE TABLE users (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email         text        NOT NULL,
    password_hash text        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_users_email ON users (lower(email));

CREATE TABLE monitors (
    id                   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id              bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name                 text        NOT NULL,
    url                  text        NOT NULL,
    method               text        NOT NULL DEFAULT 'GET',
    interval_sec         integer     NOT NULL DEFAULT 60,
    timeout_ms           integer     NOT NULL DEFAULT 10000,
    expected_status      integer     NOT NULL DEFAULT 200,
    enabled              boolean     NOT NULL DEFAULT true,
    status               text        NOT NULL DEFAULT 'PENDING',
    consecutive_failures integer     NOT NULL DEFAULT 0,
    next_check_at        timestamptz NOT NULL DEFAULT now(),
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now(),

    CONSTRAINT ck_monitors_method CHECK (method IN ('GET', 'HEAD')),
    CONSTRAINT ck_monitors_status CHECK (status IN ('PENDING', 'UP', 'DOWN')),
    CONSTRAINT ck_monitors_interval CHECK (interval_sec BETWEEN 60 AND 86400),
    -- Below the minimum interval, so checks of one monitor do not normally overlap.
    CONSTRAINT ck_monitors_timeout CHECK (timeout_ms BETWEEN 1000 AND 30000),
    CONSTRAINT ck_monitors_expected_status CHECK (expected_status BETWEEN 100 AND 599),
    CONSTRAINT ck_monitors_failures CHECK (consecutive_failures >= 0)
);

CREATE INDEX ix_monitors_user ON monitors (user_id);
-- Serves the scheduler's "which monitors are due" query.
CREATE INDEX ix_monitors_due ON monitors (next_check_at) WHERE enabled;

CREATE TABLE check_results (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    monitor_id  bigint      NOT NULL REFERENCES monitors (id) ON DELETE CASCADE,
    checked_at  timestamptz NOT NULL,
    success     boolean     NOT NULL,
    http_status integer,
    latency_ms  integer,
    error_type  text,

    CONSTRAINT ck_check_results_latency CHECK (latency_ms >= 0)
);

CREATE INDEX ix_check_results_history ON check_results (monitor_id, checked_at DESC);
