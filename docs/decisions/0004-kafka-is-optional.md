# 4. Kafka is an optional transport

- Status: accepted; lost checks are retried sooner since [0006](0006-retry-lost-checks-within-minutes.md)
- Date: 2026-12-05

## Context

[0003](0003-checkers-have-no-database-access.md) moves checks into separate checker
services that receive work through Kafka. That is the right shape for a deployment
that must isolate checks or scale them, but a heavy one for everything else:

- development with `./mvnw spring-boot:run`, which should need nothing but PostgreSQL;
- most tests, which exercise monitors, incidents and alerts, not the transport;
- a small self-hosted instance, where a broker would be the largest process.

## Decision

Where checks run is a setting, `nightjar.checks.transport`:

- `local`, the default: the application checks the monitors it claims itself, with
  the same `check-engine` a checker uses. It claims only as many as it has free slots.
- `kafka`: the application claims up to `nightjar.checks.batch-size` (500) monitors a
  second, sends them to checkers through Kafka, and stores the reports. It creates
  both topics with `nightjar.checks.partitions` partitions.

Both paths share the claim ([0001](0001-claim-due-monitors-with-skip-locked.md)) and
the code that records results, so a result means the same whichever way it came. Only
the beans in between differ, chosen with `@ConditionalOnProperty`.

Kafka is not given durability duties: nothing in it is the only copy of anything. The
database stays the source of truth, a lost request is a gap in coverage, and a request
older than `nightjar.checks.queue-timeout` (30 s) is skipped rather than checked late,
since a newer one will be due soon. Alerts never go through Kafka
([0002](0002-send-alerts-through-an-outbox.md)).

## Consequences

- Development and most tests run without a broker. The Kafka path has its own
  tests against Kafka in Testcontainers: the application's side, with the test
  playing the checkers, and the checker's side, with the test playing the
  application.
- `docker compose --profile app up` runs the Kafka setup, so the default way to try
  the project shows the full architecture.
- Two code paths must stay equivalent. They share everything but the hop, and the
  tests cover both, but a change to how checks run has two places to land.
- A single broker without replication is acceptable: losing it loses only checks in
  flight, which show as unwatched time, and checks resume when it is back.
- When Kafka is down, sending fails within seconds (`delivery.timeout.ms` is 10 s), so
  claiming is not held up. A request that cannot be sent is counted
  (`nightjar_checks_requests_total{result="failed"}`) and dropped: the monitor stays
  claimed until its next interval and the gap shows as unwatched time.

## Alternatives considered

- **Kafka always.** One code path, but every developer, test and small installation
  pays for a broker they do not need.
- **PostgreSQL as the queue for checkers** (a `check_requests` table claimed with
  `SKIP LOCKED`). No new infrastructure, but checkers would need database access,
  which [0003](0003-checkers-have-no-database-access.md) rules out.
- **RabbitMQ or Redis streams.** Either would carry the messages. Kafka's consumer
  groups and keyed partitions give per-monitor ordering and checker scaling without
  extra code, and its lag metric is the queue depth the dashboard needs.
