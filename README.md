# Nightjar

[![CI](https://github.com/VictorNagibator/nightjar/actions/workflows/ci.yml/badge.svg)](https://github.com/VictorNagibator/nightjar/actions/workflows/ci.yml)

Uptime monitoring for websites and APIs, named after a bird that is awake while
everyone else sleeps. Monitors are managed in the browser or through a REST API and
checked on schedule; outages become incidents and alerts by Telegram, email or webhook, and public status
pages show uptime to anyone. Each user signs in and sees only their own monitors;
checks cannot be turned against our own network, and limits keep one account from
overloading anyone.

**Stack:** Java 25, Spring Boot 4.2, Spring Security, PostgreSQL 18, Flyway, Kafka,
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

<sub>The screenshots show the generated history of [`scripts/demo-data.sql`](scripts/demo-data.sql); see [Try it](#try-it).</sub>

## Features

- **Scheduled HTTP checks** every minute or more, with timeouts, expected status,
  text the page must or must not contain, and a history of every result.
- **Incidents and alerts** by Telegram, email or signed webhook: a monitor goes down
  after three failures in a row, and its owner hears about it at least once, even if a
  channel is down for a while.
- **TLS certificate warnings** 14 and 3 days before the certificate of a site expires,
  on the same channels, and its expiry date on the monitor's page.
- **Honest uptime:** time when nobody was watching, such as pauses or our own downtime,
  counts neither for nor against a site.
- **Maintenance windows:** planned work opens no incident and leaves uptime alone.
- **Public status pages** with 90 days of daily uptime, cacheable by any proxy or CDN.
- **Safe to open to strangers:** SSRF protection at connect time, per-address
  connection limits, login and registration throttling, two-factor authentication, confirmed email
  addresses.
- **Scales out:** any number of web instances share one database without a
  coordinator, and checker services take work from Kafka.
- **REST API** for everything the pages do, described in OpenAPI, with personal API
  tokens for scripts and CI.
- **Observable:** Prometheus metrics and a ready-made Grafana dashboard.

## Try it

Requires only Docker:

```sh
docker compose --profile app up
```

This starts the web application, a checker service, Kafka between them and
PostgreSQL (see [How it works](#how-it-works)), using the images of the [latest
release](https://github.com/VictorNagibator/nightjar/releases/latest). Open
http://localhost:8080 and create an account; the email that confirms it arrives in
Mailpit at http://localhost:8025. Add `--build` to build the code of your checkout
instead; the first build takes a few minutes. Data stays in a Docker volume
until `docker compose down -v`. To get Telegram alerts, set `NIGHTJAR_TELEGRAM_TOKEN`
first (see [Telegram](docs/operations.md#telegram)).

To see the pages with 90 days of history instead of starting empty, load the demo
data once the application is up:

```sh
docker compose exec -T postgres psql -U nightjar -d nightjar -v ON_ERROR_STOP=1 < scripts/demo-data.sql
```

Then sign in as `demo@nightjar.local` with the password `demo-password`; the public
status page is at http://localhost:8080/status/demo. The history is generated, but
from then on the eight demo monitors are checked for real.

## How it works

```
   browser, REST API, status pages
                 │
             ┌───▼───┐      ┌────────────┐
             │  app  │◄────►│ PostgreSQL │
             └─┬───▲─┘      └────────────┘
     requests  │   │  reports
             ┌─▼───┴─┐
             │ Kafka │
             └─┬───▲─┘
         ┌─────▼───┴─────┐
         │ checker × N   │──────► monitored sites
         │ (no database) │
         └───────────────┘
```

The web application claims due monitors in PostgreSQL with `FOR UPDATE SKIP LOCKED`
and sends them through Kafka to checker services. The checkers hold no credentials,
so the part that connects to addresses users choose has nothing worth stealing.
Without Kafka, the application checks the monitors itself.

| Topic | |
| --- | --- |
| [Architecture](docs/architecture.md) | Modules, how checks run, how the pages are built |
| [Architecture decisions](docs/decisions/README.md) | Why: `SKIP LOCKED` claiming, the alert outbox, checkers without a database, optional Kafka, webhooks from the application |
| [Alerts](docs/alerts.md) | Telegram, email and webhooks: delivery, the webhook format and its signature |
| [Outages, uptime and status pages](docs/uptime.md) | What counts as an outage, how uptime is measured, what a status page shows |
| [Security](docs/security.md) | Sessions and CSRF, SSRF protection, rate limits |
| [REST API](docs/api.md) | Endpoints, Swagger UI and a curl walkthrough |
| [Running Nightjar](docs/operations.md) | Images and settings for production, metrics and Grafana, Telegram |

## Development

Requires JDK 25 and Docker.

```sh
./mvnw spring-boot:run   # the web application; starts PostgreSQL from compose.yaml
./mvnw verify            # tests use PostgreSQL and Kafka in Testcontainers
```

A few tests drive the pages in headless Chromium with Playwright, so that their
JavaScript runs too; the first run downloads the browser.
`verify` also writes a coverage report for all modules to
`coverage/target/site/jacoco-aggregate/index.html`; CI shows the totals on each run.

Tests never start the real applications, so CI also runs the whole system from
compose and drives it as a new user would: it registers, confirms the address from
Mailpit, adds a monitor and waits for its first check through Kafka. Locally:

```sh
docker compose --profile app up -d --build
scripts/smoke-test.sh
```

Open http://localhost:8080 and create an account. Health check:
http://localhost:8080/readyz

`spring-boot:run` enables the `dev` profile: it listens only on localhost and sends
the session cookie over plain HTTP. Elsewhere the cookie is marked `Secure`, so the
application must be served over HTTPS.

## License

[MIT](LICENSE) © 2026 Viktor Donskoi
