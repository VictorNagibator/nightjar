# Architecture

How Nightjar is put together, and how a monitor gets checked. The reasons behind the
main choices are in the [architecture decisions](decisions/README.md).

## Components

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
| `check-engine` | The library both use to check a site: HTTP client, SSRF protection, metrics, message format. The web application also sends webhooks through its guarded client. |

The component that connects to addresses users choose has no database credentials
and no other secrets: should someone find a way around the [SSRF
protection](security.md#protection-against-ssrf), there is little to reach
([ADR 3](decisions/0003-checkers-have-no-database-access.md)). Webhooks are the one
exception, sent by the web application under the same rules
([ADR 5](decisions/0005-send-webhooks-from-the-application.md)). Checkers scale
independently of the web application; Kafka spreads requests among them.

Kafka is optional. With `nightjar.checks.transport=local`, the default, the web
application checks the monitors itself, which is how it runs in development and in
most tests ([ADR 4](decisions/0004-kafka-is-optional.md)).

## How checks run

- Every second each instance claims due monitors with `FOR UPDATE SKIP LOCKED`, so
  several instances share the work without coordination
  ([ADR 1](decisions/0001-claim-due-monitors-with-skip-locked.md)).
- Checked locally, an instance claims only as many monitors as it has free slots
  (`nightjar.checker.max-concurrency`, 100 by default). Each check runs on a virtual
  thread, outside any transaction.
- With Kafka, an instance claims up to `nightjar.checks.batch-size` monitors (500)
  and sends a request for each, keyed by monitor, so that the reports of one monitor
  stay in order. A checker takes a request when it has a free slot. Requests older
  than `nightjar.checks.queue-timeout` (30 seconds) are skipped: the monitor will be
  due again soon, and checking a backlog late would only show stale results.
- Delivery is at most once, like a check whose instance dies. A monitor whose check
  brought no result is checked again after its interval, or five minutes if that is longer
  ([ADR 6](decisions/0006-retry-lost-checks-within-minutes.md)); a gap shows as unwatched
  time, never as a made-up outage. A report delivered twice
  is stored once. A report that cannot be stored, such as while the database restarts,
  is retried at growing intervals for up to 15 minutes, holding up the reports of its
  partition, and then skipped.
- The monitor's timeout covers the whole exchange: DNS, connection, TLS, redirects and
  response headers, and the body if the monitor checks its text. Latency is measured
  to the response headers either way.
- The body is read only for a monitor with texts to check: at most its first megabyte,
  decoded with the charset of `Content-Type` (UTF-8 if none), and searched
  case-sensitively. The status is checked first; a body without the expected text
  fails the check with `TEXT_MISSING`, one with the forbidden text with `TEXT_FOUND`.
  Only GET monitors can check texts, as a HEAD response has no body.
- Requests name themselves `Nightjar (+https://github.com/VictorNagibator/nightjar)` in
  `User-Agent`, for the owners of sites to recognise and allow.
- An address may hold characters outside ASCII, such as `https://пример.рф/цены`. It is
  kept and shown as typed, and requested as a browser does: the host as Punycode, the
  rest percent-encoded. A host with one of the few characters that Java would turn into
  another name, such as `ß`, is refused: it has to be given as Punycode.
- Redirects are followed unless the expected status is itself 3xx.
- Each TLS handshake records the server's certificate, and the result carries the one
  that expires first, with its host: across redirects, the check fails as soon as any
  of them does. See [certificate expiry](alerts.md#certificate-expiry).
- A result is discarded if the monitor was changed or paused during the check.

Set `nightjar.checks.enabled=false` to run an instance without scheduled checks.

## Pages

- Rendered on the server with Thymeleaf; htmx loads fragments and submits forms, and
  Chart.js draws response times. The scripts come from WebJars, not from a CDN.
- Each module renders its own pages and fragments: the page of a monitor (module
  `monitor`) loads statistics from `stats`, incidents from `incident` and checks from
  `checker` by URL, so no module needs another's internals.
- The Content Security Policy allows no inline scripts or styles, and htmx is set not
  to evaluate scripts or expressions in the markup it loads.
- Times are sent in UTC and shown in the account's time zone, which registration
  takes from the browser and the account page changes. Visitors of a status page see
  its owner's. See [time zones](uptime.md#time-zones).
- Charts follow a validated colour palette, light and dark. Statuses always have a word
  and a shape, not only a colour, and every chart has a table of the same values.
