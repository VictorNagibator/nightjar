# 1. Claim due monitors with FOR UPDATE SKIP LOCKED

- Status: accepted; lost checks are retried sooner since [0006](0006-retry-lost-checks-within-minutes.md)
- Date: 2026-12-02

## Context

Every monitor has an interval, and something has to notice when it is due and check
it exactly once. The web application should be able to run as several instances
behind a load balancer, so the scheduler cannot assume it is alone. A monitor checked
twice in the same round doubles the load on the user's site and may record two
results for one moment; a monitor nobody claims goes unwatched.

PostgreSQL is already required and already holds the monitors with their
`next_check_at`.

## Decision

Each instance polls once a second and claims due monitors in a single statement:

```sql
WITH due AS MATERIALIZED (
    SELECT id FROM monitors
    WHERE enabled AND next_check_at <= :now
    ORDER BY next_check_at
    LIMIT :limit
    FOR UPDATE SKIP LOCKED
)
UPDATE monitors m
SET next_check_at = :now + m.interval_sec * interval '1 second'
FROM due
WHERE m.id = due.id
RETURNING ...
```

- `SKIP LOCKED` lets concurrent instances pass over rows another one is claiming
  instead of waiting for it, so they divide the due monitors between them.
- Claiming moves `next_check_at` forward in the same statement, and the transaction
  ends right away. No lock is held while the site is checked; the claim itself is the
  reservation.
- `MATERIALIZED` keeps the planner from inlining the locking subquery and running it
  more than once.
- A partial index `ix_monitors_due (next_check_at) WHERE enabled` keeps the scan
  proportional to the due monitors, not to all of them.
- `:limit` is the number of free check slots when checking locally (see
  [0004](0004-kafka-is-optional.md)), so an instance never takes work it cannot start;
  the rest stays due for another instance.
- The result is applied later, in its own transaction, which locks the monitor row and
  discards the result if the monitor was paused, deleted or retargeted meanwhile.

Outbox delivery ([0002](0002-send-alerts-through-an-outbox.md)) claims its messages
the same way.

## Consequences

- Instances need no coordination of their own: no leader, no lock service, no
  partition assignment. Adding one adds capacity; losing one loses only the checks it
  was running.
- A claim is at most once. If an instance dies after claiming, those monitors are not
  checked until their next interval. This is visible rather than hidden: each result
  covers time only until its successor is a minute overdue, so the gap shows as
  unwatched time and counts neither for nor against uptime.
- The database is polled every second by every instance. With the partial index this
  is a cheap index range scan, but it is load that grows with instances, not with work.
- Scheduling precision is about a second, which is ample for intervals of a minute or
  more.

## Alternatives considered

- **An in-process scheduler per monitor** (a timer per row). Simple on one instance;
  with several, every instance would check every monitor unless they agree on who
  owns what, which needs exactly the coordination this avoids.
- **A leader that schedules for everyone** (Spring Integration leader election,
  ShedLock). Correct, but the leader becomes a bottleneck and a failover delay, and the
  others idle.
- **Quartz in clustered mode.** It locks with `SELECT ... FOR UPDATE` on its own
  tables, a schema and a scheduler model heavier than one query, and it serialises
  triggers through a single lock row.
- **Advisory locks per monitor.** They need a lock and an unlock per row and leak
  when a connection pool returns a session that still holds one.
