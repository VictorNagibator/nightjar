# Nightjar

Uptime monitoring for websites and APIs, named after a bird that is awake while
everyone else sleeps. Work in progress: monitors are managed through a REST API
and checked on schedule; outages become incidents and Telegram alerts. Authentication
and protection against SSRF are next.

**Stack:** Java 25, Spring Boot 4.1, PostgreSQL 18, Flyway, Spring Modulith (module
boundary tests), Testcontainers.

## Development

Requires JDK 25 and Docker.

```sh
./mvnw spring-boot:run   # starts PostgreSQL from compose.yaml automatically
./mvnw verify            # tests run against PostgreSQL in Testcontainers
```

Health check: http://localhost:8080/actuator/health

There is no authentication yet. The API therefore works only in the `dev` profile,
which listens on localhost and acts as a single local user. `spring-boot:run`
enables it; without it the application refuses to start.

## API

| Method and path | Action |
|---|---|
| `POST /api/v1/monitors` | Create; only `name` and `url` are required |
| `GET /api/v1/monitors?page=0&size=20` | List, newest first |
| `GET /api/v1/monitors/{id}` | Read |
| `PUT /api/v1/monitors/{id}` | Replace all settings; `enabled: false` pauses |
| `DELETE /api/v1/monitors/{id}` | Delete with its history |
| `GET /api/v1/monitors/{id}/checks?limit=50&before=<time>` | Check history, newest first; pass `nextBefore` as `before` for the next page |
| `GET /api/v1/monitors/{id}/incidents?limit=50&before=<id>` | Incidents, newest first |
| `POST /api/v1/telegram/link` | Create a one-time link that connects a Telegram chat |
| `GET /api/v1/telegram` | Whether Telegram is connected |
| `DELETE /api/v1/telegram` | Disconnect Telegram |

Errors are returned as problem details (RFC 9457).

```sh
curl -H 'Content-Type: application/json' \
  -d '{"name": "Example", "url": "https://example.com"}' \
  http://localhost:8080/api/v1/monitors
```

## How checks run

- Every second each instance claims due monitors with `FOR UPDATE SKIP LOCKED`, so
  several instances share the work without coordination.
- An instance claims only as many monitors as it has free slots
  (`nightjar.checker.max-concurrency`, 100 by default). Each check runs on a virtual
  thread, outside any transaction.
- The monitor's timeout covers the whole exchange: DNS, connection, TLS, redirects and
  response headers. The body is never read.
- Redirects are followed unless the expected status is itself 3xx.
- A result is discarded if the monitor was changed or paused during the check.

Set `nightjar.checker.enabled=false` to run an instance without scheduled checks.

## Outages and alerts

- A monitor goes down after three failures in a row, rechecked every 15 seconds, and
  recovers on the first success. The incident starts at the first failure.
- If a check gets no response and the control hosts are unreachable too, the fault is
  on our side and the result is discarded (`nightjar.checker.control-hosts`).
- Pausing, resuming or retargeting a monitor cancels its open incident without an alert.
- Alerts are written to an outbox in the transaction that changes the incident, then
  sent with retries. Delivery is at least once, and a recovery never overtakes the
  outage it ends.

## Telegram

Create a bot with [@BotFather](https://t.me/BotFather) and pass its token as
`NIGHTJAR_TELEGRAM_TOKEN`. In the `dev` profile it can also be put in
`~/.config/nightjar/env`. Without a token, alerts are off.

Telegram allows one receiver per bot: with several instances, set
`nightjar.telegram.poll-updates=false` on all but one. All of them send alerts.
