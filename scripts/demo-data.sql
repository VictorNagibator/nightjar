-- Demo data: an account with eight monitors, 90 days of history, a few past outages,
-- two ongoing ones and a public status page. The README screenshots show this data.
--
-- Run it once the application has created the schema:
--   docker compose exec -T postgres psql -U nightjar -d nightjar -v ON_ERROR_STOP=1 < scripts/demo-data.sql
--
-- Then sign in at http://localhost:8080 as demo@nightjar.local with the password
-- demo-password; the status page is at http://localhost:8080/status/demo.
--
-- The history is generated; from now on the monitors are checked for real, once a
-- minute, while the application runs. Running the script again replaces the demo
-- account and everything it owns. Never run it against a production database.

BEGIN;

DELETE FROM users WHERE lower(email) = 'demo@nightjar.local';

-- The same history on every run, apart from where "now" falls.
SELECT setseed(0.42) \g /dev/null

INSERT INTO users (email, password_hash, created_at, email_verified_at)
VALUES ('demo@nightjar.local', '{bcrypt}$2b$10$6FVB1jNAylrImDzxLynJmO1etf7KU2zTzTmOBkDMx3NTFrLk5seRO',
        now() - interval '90 days', now() - interval '90 days');

CREATE TEMP TABLE demo_monitor (
    name       text PRIMARY KEY,
    url        text,
    method     text,
    latency_ms int,     -- typical response time
    offset_sec int,     -- spreads the checks over the minute
    on_page    boolean, -- shown on the status page
    show_url   boolean
) ON COMMIT DROP;

INSERT INTO demo_monitor VALUES
    ('Example',      'https://example.com',                          'GET',  120,  3, true,  true),
    ('Wikipedia',    'https://www.wikipedia.org',                    'GET',  180, 11, true,  true),
    ('GitHub',       'https://github.com',                           'HEAD', 240, 19, true,  false),
    ('Python docs',  'https://docs.python.org/3/',                   'GET',  160, 26, true,  true),
    ('Debian',       'https://www.debian.org',                       'GET',  210, 34, true,  false),
    ('Mozilla',      'https://www.mozilla.org/en-US/',               'GET',  290, 41, true,  false),
    -- These two fail for real, so the alerts and the failure charts have something to show.
    ('Missing page', 'https://github.com/nightjar-demo-missing-page', 'GET',  230, 48, false, false),
    ('Expired TLS',  'https://expired.badssl.com/',                  'GET',  150, 55, false, false);

-- Past outages, and the two that are still going on (no duration).
CREATE TEMP TABLE demo_incident (
    name     text,
    ago      interval,
    duration interval,
    cause    text
) ON COMMIT DROP;

INSERT INTO demo_incident VALUES
    ('Example',      '75 days 1 hour',    '25 minutes',         'TLS error'),
    ('Wikipedia',    '61 days 7 hours',   '18 minutes',         'No response in time'),
    ('Debian',       '52 days 20 hours',  '2 hours 10 minutes', 'Host name could not be resolved'),
    ('GitHub',       '34 days 2 hours',   '47 minutes',         'Unexpected HTTP status 503'),
    ('Mozilla',      '17 days 4 hours',   '12 minutes',         'Unexpected HTTP status 502'),
    ('GitHub',       '9 days 13 hours',   '6 minutes',          'Connection failed'),
    ('Python docs',  '3 days 5 hours',    '9 minutes',          'No response in time'),
    ('Expired TLS',  '2 hours 15 minutes', NULL,                'TLS error'),
    ('Missing page', '47 minutes',         NULL,                'Unexpected HTTP status 404');

-- Hours before this come from monitor_hourly_stats, later ones from check_results.
UPDATE stats_aggregation SET aggregated_until = COALESCE(aggregated_until, date_trunc('hour', now()));

INSERT INTO monitors (user_id, name, url, method, created_at, updated_at)
SELECT u.id, d.name, d.url, d.method, now() - interval '90 days', now() - interval '90 days'
FROM users u CROSS JOIN demo_monitor d
WHERE u.email = 'demo@nightjar.local';

CREATE TEMP TABLE demo ON COMMIT DROP AS
SELECT m.id, d.*
FROM monitors m
JOIN users u ON u.id = m.user_id AND u.email = 'demo@nightjar.local'
JOIN demo_monitor d ON d.name = m.name;

INSERT INTO incidents (monitor_id, started_at, resolved_at, resolution, cause)
SELECT d.id, date_trunc('minute', now() - i.ago),
       date_trunc('minute', now() - i.ago) + i.duration,
       CASE WHEN i.duration IS NOT NULL THEN 'RECOVERED' END,
       i.cause
FROM demo_incident i JOIN demo d USING (name);

-- Stored hours: from 90 days ago, today included, up to aggregated_until. A three-hour
-- gap 40 days ago, when nothing was checked, shows how the pages treat unwatched time.
INSERT INTO monitor_hourly_stats
    (monitor_id, hour, observed_ms, down_ms, checks, failed_checks, avg_latency_ms, p95_latency_ms)
SELECT id, hour, 3600000, down_ms, 60, round(down_ms / 60000.0)::int, avg_latency, round(avg_latency * (1.3 + 0.5 * random()))::int
FROM (
    SELECT d.id, h.hour,
           COALESCE((SELECT sum(extract(epoch FROM
                         LEAST(COALESCE(i.resolved_at, now()), h.hour + interval '1 hour') - GREATEST(i.started_at, h.hour)))
                     FROM incidents i
                     WHERE i.monitor_id = d.id AND i.started_at < h.hour + interval '1 hour'
                       AND COALESCE(i.resolved_at, now()) > h.hour), 0)::bigint * 1000 AS down_ms,
           -- Slower in the evening (UTC), with some noise.
           round(d.latency_ms * (1 + 0.15 * sin(extract(hour FROM h.hour) / 24 * 2 * pi() - 2))
                 * (0.9 + 0.2 * random()))::int AS avg_latency
    FROM demo d
    CROSS JOIN generate_series(date_trunc('day', now()) - interval '89 days',
                               (SELECT aggregated_until FROM stats_aggregation) - interval '1 hour',
                               interval '1 hour') AS h(hour)
    WHERE h.hour NOT BETWEEN date_trunc('day', now()) - interval '40 days' + interval '9 hours'
                         AND date_trunc('day', now()) - interval '40 days' + interval '11 hours'
) AS hours;

-- Individual checks over the last six hours: the recent checks on a monitor's page, and
-- the hours after aggregated_until, which are computed from them.
INSERT INTO check_results (monitor_id, checked_at, covers_until, success, http_status, latency_ms, error_type)
SELECT c.id, c.checked_at, c.checked_at + interval '1 minute', NOT c.failing,
       CASE WHEN NOT c.failing THEN 200 WHEN c.cause LIKE 'Unexpected HTTP status%' THEN 404 END,
       CASE WHEN c.cause = 'TLS error' THEN NULL ELSE round(c.latency_ms * (0.8 + 0.5 * random()) ^ 2)::int END,
       CASE WHEN NOT c.failing THEN NULL WHEN c.cause = 'TLS error' THEN 'TLS' ELSE 'UNEXPECTED_STATUS' END
FROM (
    SELECT d.id, d.latency_ms, t.checked_at, i.cause, i.id IS NOT NULL AS failing
    FROM demo d
    CROSS JOIN generate_series(date_trunc('minute', now() - interval '6 hours'), now(), interval '1 minute') AS g(minute)
    CROSS JOIN LATERAL (SELECT g.minute + d.offset_sec * interval '1 second' AS checked_at) AS t
    LEFT JOIN incidents i ON i.monitor_id = d.id AND i.started_at <= t.checked_at
                         AND COALESCE(i.resolved_at, 'infinity') > t.checked_at
    WHERE t.checked_at < now()
) AS c;

-- Real checks pick up where the generated ones end, so that no time is covered twice.
UPDATE monitors m
SET next_check_at = last.covers_until,
    status = CASE WHEN open.started_at IS NULL THEN 'UP' ELSE 'DOWN' END,
    failing_since = open.started_at,
    consecutive_failures = (SELECT count(*) FROM check_results c
                            WHERE c.monitor_id = m.id AND c.checked_at >= open.started_at)
FROM demo d
CROSS JOIN LATERAL (SELECT max(covers_until) AS covers_until FROM check_results WHERE monitor_id = d.id) AS last
LEFT JOIN incidents open ON open.monitor_id = d.id AND open.resolved_at IS NULL
WHERE m.id = d.id;

INSERT INTO status_pages (user_id, slug, title)
SELECT id, 'demo', 'Demo services' FROM users WHERE email = 'demo@nightjar.local';

INSERT INTO status_page_monitors (status_page_id, monitor_id, show_url)
SELECT p.id, d.id, d.show_url
FROM status_pages p CROSS JOIN demo d
WHERE p.slug = 'demo' AND d.on_page;

COMMIT;
