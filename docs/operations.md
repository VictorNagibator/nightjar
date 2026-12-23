# Running Nightjar

Deploying the images, watching them with Prometheus and Grafana, and connecting
Telegram.

## Production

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
- Optionally `NIGHTJAR_TELEGRAM_TOKEN`, and a mail server (see [Email](#email)).
- For checker services: `NIGHTJAR_CHECKS_TRANSPORT=kafka` and
  `SPRING_KAFKA_BOOTSTRAP_SERVERS`, which a checker needs as well. Topics are created
  with 6 partitions (`nightjar.checks.partitions`), enough for 6 checkers.
  Upgrade checkers before the web application: a checker before 1.0.2 ignores the
  texts that a monitor checks and judges by status alone.

Liveness and readiness probes are at `/livez` and `/readyz`. Actuator listens on its
own port, 8081 in both applications, which must stay unpublished: Prometheus scrapes
`/actuator/prometheus` there without credentials.

On `SIGTERM` both finish the checks under way and store or report their results, which
takes over a minute at worst. Give them 75 seconds before killing them: `docker stop`
waits only 10 by default (`stop_grace_period` in Compose, `--time` on the command line).

Several instances can share one database: checks, aggregation and rate limits that
matter (logins, registrations) are coordinated in PostgreSQL.

## Metrics

Prometheus scrapes the web application and every checker, and Grafana shows a
ready-made dashboard:

```sh
docker compose --profile app --profile monitoring up
```

![Grafana dashboard: monitors and incidents, checks per minute, check duration, failures by cause, checker saturation, check requests and Kafka backlog](screenshots/grafana.png)

Grafana is at http://localhost:3000 (read-only without signing in), Prometheus at
http://localhost:9090. Besides the standard JVM, HTTP and connection pool metrics,
the application reports its own:

| Metric | What it shows |
| --- | --- |
| `nightjar_checks_seconds` | Duration of checks, a histogram by `result` (success, failure, discarded, skipped) and `error` (TIMEOUT, DNS, …) |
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

## Email

With a mail server, new accounts confirm their address, users can reset a forgotten
password ([details](security.md#email-confirmation-and-password-reset)) and turn on
[alerts by email](alerts.md):

- `SPRING_MAIL_HOST`, `_PORT`, `_USERNAME` and `_PASSWORD`, as for any Spring Boot
  application; `SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE=true` where the server
  wants it.
- `NIGHTJAR_MAIL_BASE_URL`, where users reach the application, for the links:
  `https://nightjar.example.com`. The application does not start without it once a
  mail host is set.
- `NIGHTJAR_MAIL_FROM`, the sender, `Nightjar <nightjar@localhost>` by default.

Emails go out while the request waits, with 5-second timeouts. If the server does not
take one, the user can ask again at once. Alerts go out from the outbox instead, and
are retried. Compose sends them to Mailpit.

## Telegram

Create a bot with [@BotFather](https://t.me/BotFather) and pass its token as
`NIGHTJAR_TELEGRAM_TOKEN`. In the `dev` profile it can also be put in
`~/.config/nightjar/env`. Without a token, Telegram alerts are off.

Telegram allows one receiver per bot: with several instances, set
`nightjar.telegram.poll-updates=false` on all but one. All of them send alerts.

## Webhooks

Webhooks need no setup: users add them on the Alerts page. They are posted by the web
application under the same address rules as checks, so it must be able to reach the
internet. Addresses in private networks are refused unless listed in
`NIGHTJAR_CHECKER_ALLOWEDNETWORKS` (CIDR, comma-separated), which then applies to both;
see [Alerts](alerts.md#which-addresses).
