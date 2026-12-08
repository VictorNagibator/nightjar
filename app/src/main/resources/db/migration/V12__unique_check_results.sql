-- A check is stored once: a report that Kafka delivers twice must not count twice, nor
-- cover the same time twice. Duplicates stored so far are removed, oldest kept.
DELETE FROM check_results c
USING check_results earlier
WHERE earlier.monitor_id = c.monitor_id AND earlier.checked_at = c.checked_at AND earlier.id < c.id;

-- Replaces the plain index on the same columns.
CREATE UNIQUE INDEX uq_check_results_monitor_time ON check_results (monitor_id, checked_at DESC);
DROP INDEX ix_check_results_history;
