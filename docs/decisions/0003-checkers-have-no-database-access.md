# 3. Checker services have no database access

- Status: accepted
- Date: 2026-12-05

## Context

A check sends an HTTP request to a URL that any registered user chooses. That makes
the component running checks the most exposed part of the system: it is a request
forgery service by design, and only the SSRF protection in `check-engine` stands
between a user and whatever the checker can reach (see the README on SSRF).

Until then, the web application ran checks itself, with the database credentials, the
Telegram token and the session store in the same process and on the same network.

Checks are also the part that grows with load: their number grows with monitors,
while the web side grows with visitors.

## Decision

Checks can run in a separate service, `checker`, that holds no secrets and talks to
nothing but Kafka and the sites it checks.

- `check-engine` is a library with no Spring Data or JDBC dependency: the HTTP
  client, the address policy, connection limits, metrics, and the message format
  (`CheckRequest`, `CheckReport` as JSON).
- The web application claims due monitors, as before, and publishes a `CheckRequest`
  per monitor carrying everything a check needs: URL, method, timeout, expected status
  and a deadline.
- A checker takes a request when it has a free slot, checks the site and publishes a
  `CheckReport` with the request and the result. It has no other input and no state
  beyond the checks it is running.
- The web application consumes reports and applies them exactly as local results: it
  discards results for monitors changed since the claim, and stores a report
  delivered twice only once (keyed by monitor and `checked_at`).
- Messages are keyed by monitor id, so the requests and reports of one monitor stay
  in one partition, in order.
- Readers ignore unknown JSON fields, so a newer application and an older checker, or
  the reverse, can run side by side during a rolling update.

## Consequences

- A way around the SSRF protection reaches a process with no credentials, on a
  network that need not include the database. The blast radius is the checker's own
  network position, which can be placed in its own segment.
- Checkers scale on their own, up to the number of partitions (6 by default); compose
  can run `--scale checker=3`.
- A checker has a much smaller surface to update and audit, and it cannot corrupt
  data: the application validates every report against the current monitor.
- Checks now need a message broker, a third moving part in production (see
  [0004](0004-kafka-is-optional.md) for why it is optional).
- Delivery stays at most once, as before: a request is acknowledged when its check
  starts, so a checker that dies loses its running checks, which then show as
  unwatched time. Nothing is checked twice.
- The control-host check, which tells a dead site from our own lost network, runs in
  the checker, where the network is.

## Alternatives considered

- **Checkers with read-only database access.** Smaller change, but a compromised
  checker could still read every user's email and password hash.
- **Checkers calling the application's API** for work and results. No broker, but the
  checker then holds a credential for the application, and the application must
  balance work between checkers itself, which Kafka's consumer groups already do.
- **Keep checks in the application, behind an egress proxy.** Limits where requests
  go but leaves the secrets in the process that makes them.
