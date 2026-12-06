# Nightjar

[![CI](https://github.com/VictorNagibator/nightjar/actions/workflows/ci.yml/badge.svg)](https://github.com/VictorNagibator/nightjar/actions/workflows/ci.yml)

Uptime monitoring for websites and APIs, named after a bird that is awake while
everyone else sleeps. Monitors are managed in the browser or through a REST API and
checked on schedule; outages become incidents and Telegram alerts, and public status
pages show uptime to anyone. Each user signs in and sees only their own monitors;
checks cannot be turned against our own network, and limits keep one account from
overloading anyone.

**Stack:** Java 25, Spring Boot 4.1, Spring Security, PostgreSQL 18, Flyway, Kafka,
Spring Modulith (module boundary tests), Testcontainers; Thymeleaf, htmx and Chart.js
for the pages; Prometheus and Grafana.

![Monitor list](docs/screenshots/monitors.png)

<table>
<tr>
<td><img src="docs/screenshots/monitor.png" alt="A monitor: uptime by period, hourly uptime strip and response times"></td>
<td><img src="docs/screenshots/status-page.png" alt="A public status page with 90 days of daily uptime"></td>
</tr>
<tr>
<td>A monitor: uptime, outages by hour, response times</td>
<td>A public status page, viewable without signing in</td>
</tr>
</table>

<sub>The screenshots show generated demo data.</sub>

## Try it

Requires only Docker:

```sh
docker compose --profile app up
```

This starts the web application, a checker service, Kafka between them and
PostgreSQL (see [Architecture](#architecture)), using the images of the [latest
release](https://github.com/VictorNagibator/nightjar/releases/latest). Open
http://localhost:8080 and create an account. Add `--build` to build the code of your
checkout instead; the first build takes a few minutes. Data stays in a Docker volume
until `docker compose down -v`. To get Telegram alerts, set `NIGHTJAR_TELEGRAM_TOKEN`
first (see [Telegram](#telegram)).

To see the pages with 90 days of history instead of starting empty, load the demo
data once the application is up:

```sh
docker compose exec -T postgres psql -U nightjar -d nightjar -v ON_ERROR_STOP=1 < scripts/demo-data.sql
```

Then sign in as `demo@nightjar.local` with the password `demo-password`; the public
status page is at http://localhost:8080/status/demo. The history is generated, but
from then on the eight demo monitors are checked for real.

## Architecture

```
            browser, REST API, status pages
                          │
                ┌─────────▼─────────┐        ┌────────────┐
                │        app        │◄──────►│ PostgreSQL │
                │  claims due       │        └────────────┘
                │  monitors, stores │
                │  results          │
                └──┬─────────────▲──┘
     check-requests│             │check-reports
                ┌──▼─────────────┴──┐
                │       Kafka       │
                └──┬─────────────▲──┘
                ┌──▼─────────────┴──┐
                │ checker × N       │──────► monitored sites
                │ no database       │
                └───────────────────┘
```

| Module | What it is |
| --- | --- |
| `app` | The web application: pages, API, monitors, incidents, alerts, status pages. Claims due monitors and stores the results. |
| `checker` | A checker service: takes requests from Kafka, checks the sites and reports back. |
| `check-engine` | The library both use to check a site: HTTP client, SSRF protection, metrics, message format. |

The component that connects to addresses users choose has no database credentials
and no other secrets: should someone find a way around the [SSRF
protection](#protection-against-ssrf), there is little to reach. Checkers scale
independently of the web application; Kafka spreads requests among them.

Kafka is optional. With `nightjar.checks.transport=local`, the default, the web
application checks the monitors itself, which is how it runs in development and in
most tests.

The reasons behind these choices, and what they cost, are recorded in
[architecture decisions](docs/decisions/README.md).

## Development

Requires JDK 25 and Docker.

```sh
./mvnw spring-boot:run   # the web application; starts PostgreSQL from compose.yaml
./mvnw verify            # tests use PostgreSQL and Kafka in Testcontainers
```

Open http://localhost:8080 and create an account. Health check:
http://localhost:8080/readyz

`spring-boot:run` enables the `dev` profile: it listens only on localhost and sends
the session cookie over plain HTTP. Elsewhere the cookie is marked `Secure`, so the
application must be served over HTTPS.

## Pages

- Rendered on the server with Thymeleaf; htmx loads fragments and submits forms, and
  Chart.js draws response times. The scripts come from WebJars, not from a CDN.
- Each module renders its own pages and fragments: the page of a monitor (module
  `monitor`) loads statistics from `stats`, incidents from `incident` and checks from
  `checker` by URL, so no module needs another's internals.
- The Content Security Policy allows no inline scripts or styles, and htmx is set not
  to evaluate scripts or expressions in the markup it loads.
- Times are sent in UTC and shown in the viewer's time zone. Daily statistics are
  grouped by days in UTC.
- Charts follow a validated colour palette, light and dark. Statuses always have a word
  and a shape, not only a colour, and every chart has a table of the same values.

## API

| Method and path | Action |
|---|---|
| `POST /api/v1/auth/register` | Create an account: `email`, `password` (10 characters to 72 bytes) |
| `POST /api/v1/auth/login` | Sign in with form fields `email` and `password` |
| `POST /api/v1/auth/logout` | Sign out |
| `GET /api/v1/auth/me` | The signed-in user |
| `POST /api/v1/monitors` | Create; only `name` and `url` are required |
| `GET /api/v1/monitors?page=0&size=20` | List, newest first |
| `GET /api/v1/monitors/{id}` | Read |
| `PUT /api/v1/monitors/{id}` | Replace all settings; `enabled: false` pauses |
| `DELETE /api/v1/monitors/{id}` | Delete with its history |
| `GET /api/v1/monitors/{id}/checks?limit=50&before=<time>` | Check history, newest first; pass `nextBefore` as `before` for the next page |
| `GET /api/v1/monitors/{id}/incidents?limit=50&before=<id>` | Incidents, newest first |
| `GET /api/v1/monitors/{id}/uptime` | Uptime over the last 24 hours, 7, 30 and 90 days |
| `GET /api/v1/monitors/{id}/stats?from=<time>&to=<time>` | Hourly uptime, checks and latency (average, p95), up to 90 days; the last 24 hours by default |
| `POST /api/v1/telegram/link` | Create a one-time link that connects a Telegram chat |
| `GET /api/v1/telegram` | Whether Telegram is connected |
| `DELETE /api/v1/telegram` | Disconnect Telegram |

Errors are returned as problem details (RFC 9457).

## Authentication

- Sessions, not tokens: the client holds only the `SESSION` cookie, `HttpOnly` and
  `SameSite=Lax`. Sessions are kept in PostgreSQL, so they survive restarts and every
  instance sees them. The session id changes on login.
- Every response without an `XSRF-TOKEN` cookie sets one. Unsafe requests must send
  its value in the `X-XSRF-TOKEN` header. The token changes on login.
- Passwords are hashed with BCrypt. A wrong password and an unknown email get the same
  answer, which takes about as long.

With curl, keep the cookies in a jar and copy the token into the header:

```sh
jar=$(mktemp)
xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$jar"; }
curl -s -c "$jar" -o /dev/null http://localhost:8080/livez

curl -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" -H 'Content-Type: application/json' \
  -d '{"email": "me@example.com", "password": "a long passphrase"}' \
  http://localhost:8080/api/v1/auth/register
curl -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" \
  -d email=me@example.com -d 'password=a long passphrase' \
  http://localhost:8080/api/v1/auth/login

curl -b "$jar" -c "$jar" -H "X-XSRF-TOKEN: $(xsrf)" -H 'Content-Type: application/json' \
  -d '{"name": "Example", "url": "https://example.com"}' \
  http://localhost:8080/api/v1/monitors
```

## How checks run

- Every second each instance claims due monitors with `FOR UPDATE SKIP LOCKED`, so
  several instances share the work without coordination.
- Checked locally, an instance claims only as many monitors as it has free slots
  (`nightjar.checker.max-concurrency`, 100 by default). Each check runs on a virtual
  thread, outside any transaction.
- With Kafka, an instance claims up to `nightjar.checks.batch-size` monitors (500)
  and sends a request for each, keyed by monitor, so that the reports of one monitor
  stay in order. A checker takes a request when it has a free slot. Requests older
  than `nightjar.checks.queue-timeout` (30 seconds) are skipped: the monitor will be
  due again soon, and checking a backlog late would only show stale results.
- Delivery is at most once, like a check whose instance dies: a lost request leaves a
  gap that shows as unwatched time, never a made-up outage. A report delivered twice
  is stored once.
- The monitor's timeout covers the whole exchange: DNS, connection, TLS, redirects and
  response headers. The body is never read.
- Redirects are followed unless the expected status is itself 3xx.
- A result is discarded if the monitor was changed or paused during the check.

Set `nightjar.checks.enabled=false` to run an instance without scheduled checks.

## Protection against SSRF

Anyone can make the checker send requests, so it must not reach what lies behind it:
the database, the cloud metadata service at `169.254.169.254`, other internal hosts.

- The address is checked when the socket connects, after the DNS lookup. This covers
  IP literals, names that resolve to private addresses, every redirect, and DNS
  rebinding: the connection goes to exactly the address that was checked.
- IPv4: every special-purpose block that is not globally reachable is refused
  (RFC 6890): private, loopback, link-local, carrier-grade NAT, multicast, reserved.
- IPv6: only global unicast (`2000::/3`) is allowed, minus Teredo, 6to4 and
  documentation ranges. This also refuses IPv4-mapped and NAT64 forms of private
  addresses. Sites reachable only through NAT64 cannot be monitored.
- Such a check fails with `FORBIDDEN_ADDRESS`, without a connection attempt.

A self-hosted instance may need to watch its own intranet: list the networks in
`nightjar.checker.allowed-networks`, for example `10.1.0.0/16`.

## Limits

- A user may have up to 50 monitors (`nightjar.monitors.max-per-user`). With the
  minimum interval of a minute, this also bounds how many requests one account can
  make the checker send.
- An instance opens at most 10 connections to one IP address at a time
  (`nightjar.checker.max-connections-per-address`), so many monitors cannot become
  a flood against one server. It counts addresses, not host names, which wildcard DNS
  makes free to multiply. Further checks wait, and the wait counts towards their
  timeout: a server that many monitors watch and that answers slowly may be reported
  as timing out.
- Logins: after 5 failures for one email, or 20 from one client address (an IPv6
  /64 counts as one), logins are refused with 429 and `Retry-After` for the rest of
  15 minutes, even with the right password (`nightjar.login.*`). The counts are kept
  in PostgreSQL, shared by every instance, and only as hashes. Behind a reverse proxy,
  set `server.forward-headers-strategy` so that the client's address is seen rather
  than the proxy's.
- Registrations: 5 attempts per client address an hour (`nightjar.registration.*`),
  counted the same way and answered with 429 and `Retry-After` beyond that. Every
  valid attempt counts, including one with a taken email, since its answer reveals that
  the account exists.

## Outages and alerts

- A monitor goes down after three failures in a row, rechecked every 15 seconds, and
  recovers on the first success. The incident starts at the first failure.
- If a check gets no response and the control hosts are unreachable too, the fault is
  on our side and the result is discarded (`nightjar.checker.control-hosts`).
- Pausing, resuming or retargeting a monitor cancels its open incident without an alert.
- Alerts are written to an outbox in the transaction that changes the incident, then
  sent with retries. Delivery is at least once, and a recovery never overtakes the
  outage it ends.

## Uptime and history

- Uptime is the share of watched time that the monitor spent outside incidents. Each
  check result covers the time until the next check, or until that one is a minute
  overdue. Time that no result covers was not watched and counts neither way: pauses,
  and the checker's own downtime, including checks discarded because our network was
  down.
- Downtime comes from incidents, not from single failed checks: a failure that is not
  confirmed does not count. An incident starts at its first failure, so the time until
  it is confirmed does.
- Every five minutes, hours that ended at least five minutes ago are aggregated into
  hourly statistics. Only checks started within an hour affect it, so the result is
  final. Instances take turns, and after a stop they catch up a day at a time. Hours
  since are computed from the check results on request.
- Check results are kept for 30 days, hourly statistics for 400
  (`nightjar.stats.check-retention`, `nightjar.stats.hourly-retention`). Results are
  never deleted before the hours that they cover are aggregated.

## Status pages

A user can publish up to 10 status pages (`nightjar.status-pages.max-per-user`) at
`/status/{address}`, each showing the monitors they pick: name, current state, and
uptime by day over 90 days. A monitor's URL is shown only if the owner ticks it;
nothing else about the monitor or the owner is.

- Public pages are the same for every visitor. Their own security chain ignores the
  session and sets no cookie, so they carry `Cache-Control: public` and a proxy or CDN
  may keep them.
- Each instance keeps a computed page in memory for a minute
  (`nightjar.status-pages.cache-ttl`), unknown addresses included, so visitors cost
  no database queries in between. An owner's changes show at once on the instance
  that saved them, and within the minute on the others.
- A client network may request 120 public pages a minute per instance
  (`nightjar.status-pages.requests-per-minute`), counted in memory; beyond that the
  answer is 429 with `Retry-After`.
- The page reads monitors through the owner, so a monitor that changed hands drops
  off the page.

## Running in production

Each release publishes both applications as images for amd64 and arm64:
`ghcr.io/victornagibator/nightjar-app` and `ghcr.io/victornagibator/nightjar-checker`,
tagged with the version (`1.0.0`, `1.0`, `1`) and `latest`. The `Dockerfile` builds
either one, the web application by default and the checker with
`--build-arg MODULE=checker`. Both run as an unprivileged user. The web
application needs:

- `SPRING_DATASOURCE_URL`, `_USERNAME` and `_PASSWORD` for PostgreSQL; Flyway creates
  the schema on start.
- HTTPS in front of it: the session cookie is `Secure`. Behind a reverse proxy, set
  `SERVER_FORWARD_HEADERS_STRATEGY=native`, so that rate limits see the client's
  address rather than the proxy's. Set it only if the proxy is the sole way in: the
  header is trusted from any private address, and in Docker a client that bypasses
  the proxy arrives from one, free to claim any address.
- Optionally `NIGHTJAR_TELEGRAM_TOKEN`.
- For checker services: `NIGHTJAR_CHECKS_TRANSPORT=kafka` and
  `SPRING_KAFKA_BOOTSTRAP_SERVERS`, which a checker needs as well. Topics are created
  with 6 partitions (`nightjar.checks.partitions`), enough for 6 checkers.

Liveness and readiness probes are at `/livez` and `/readyz`. Actuator listens on its
own port, 8081 in both applications, which must stay unpublished: Prometheus scrapes
`/actuator/prometheus` there without credentials.

Several instances can share one database: checks, aggregation and rate limits that
matter (logins, registrations) are coordinated in PostgreSQL.

## Metrics

Prometheus scrapes the web application and every checker, and Grafana shows a
ready-made dashboard:

```sh
docker compose --profile app --profile monitoring up
```

![Grafana dashboard: monitors and incidents, checks per minute, check duration, failures by cause, checker saturation, check requests and Kafka backlog](docs/screenshots/grafana.png)

Grafana is at http://localhost:3000 (read-only without signing in), Prometheus at
http://localhost:9090. Besides the standard JVM, HTTP and connection pool metrics,
the application reports its own:

| Metric | What it shows |
| --- | --- |
| `nightjar_checks_seconds` | Duration of checks, a histogram by `result` (success, failure, discarded) and `error` (TIMEOUT, DNS, …) |
| `nightjar_checks_active`, `_capacity` | Checks running at once, and how many an instance allows |
| `nightjar_checks_requests_total`, `nightjar_checks_expired_total` | With Kafka: requests sent by `result` (sent, failed); requests skipped past their deadline |
| `kafka_consumer_fetch_manager_records_lag_max` | With Kafka: messages waiting for the checkers (`job="nightjar-checker"`) and for the application |
| `nightjar_monitors` | Monitors by `status`: up, down, pending, paused |
| `nightjar_incidents_total`, `nightjar_incidents_open` | Incidents opened and recovered; incidents open now |
| `nightjar_notifications_total`, `_pending` | Telegram deliveries by `result`; alerts waiting |

Tags have only a few values each: monitors and users are never told apart, which would
make a series of each. The counts of monitors, open incidents and waiting alerts come
from the database every 30 seconds, so every instance reports the same: the dashboard
takes their maximum, not their sum.

## Telegram

Create a bot with [@BotFather](https://t.me/BotFather) and pass its token as
`NIGHTJAR_TELEGRAM_TOKEN`. In the `dev` profile it can also be put in
`~/.config/nightjar/env`. Without a token, alerts are off.

Telegram allows one receiver per bot: with several instances, set
`nightjar.telegram.poll-updates=false` on all but one. All of them send alerts.

## License

[MIT](LICENSE) © 2026 Viktor Donskoi
