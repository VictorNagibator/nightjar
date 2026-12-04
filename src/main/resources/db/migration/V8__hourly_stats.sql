-- One row per monitor and hour (UTC) in which the monitor was checked or watched.
-- observed_ms: time covered by checks; down_ms: covered time within incidents.
CREATE TABLE monitor_hourly_stats (
    monitor_id     bigint      NOT NULL REFERENCES monitors (id) ON DELETE CASCADE,
    hour           timestamptz NOT NULL,
    observed_ms    bigint      NOT NULL,
    down_ms        bigint      NOT NULL,
    checks         integer     NOT NULL,
    failed_checks  integer     NOT NULL,
    avg_latency_ms integer,
    p95_latency_ms integer,

    PRIMARY KEY (monitor_id, hour),
    CONSTRAINT ck_monitor_hourly_stats_time CHECK (down_ms BETWEEN 0 AND observed_ms AND observed_ms <= 3600000),
    CONSTRAINT ck_monitor_hourly_stats_checks CHECK (failed_checks BETWEEN 0 AND checks)
);

CREATE INDEX ix_monitor_hourly_stats_hour ON monitor_hourly_stats (hour);

-- Hours before aggregated_until are final and stored above. A single row, which also
-- serves as the lock that keeps instances from aggregating at the same time.
CREATE TABLE stats_aggregation (
    id               boolean     PRIMARY KEY DEFAULT true,
    aggregated_until timestamptz,

    CONSTRAINT ck_stats_aggregation_single CHECK (id)
);

INSERT INTO stats_aggregation DEFAULT VALUES;

-- Aggregation and pruning read check results by time across all monitors.
CREATE INDEX ix_check_results_time ON check_results (checked_at);
