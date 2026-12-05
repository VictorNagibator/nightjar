-- Each result covers the time from its check until the next check, or until the next
-- one is overdue. A gap means nobody was watching: the monitor was paused or the
-- checker was down. Uptime counts only covered time.
ALTER TABLE check_results ADD COLUMN covers_until timestamptz;

-- Existing results: until the next result, but at most a minute past the monitor's
-- current interval.
UPDATE check_results c
SET covers_until = LEAST(
        c.checked_at + (m.interval_sec + 60) * interval '1 second',
        (SELECT min(n.checked_at) FROM check_results n
         WHERE n.monitor_id = c.monitor_id AND n.checked_at > c.checked_at))
FROM monitors m
WHERE m.id = c.monitor_id;

ALTER TABLE check_results
    ALTER COLUMN covers_until SET NOT NULL,
    ADD CONSTRAINT ck_check_results_coverage CHECK (covers_until >= checked_at);
