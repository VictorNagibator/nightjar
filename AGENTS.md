# AGENTS.md

Guidance for AI coding agents working in this repository. `CLAUDE.md` only imports this file: make changes here.

Nightjar is an uptime monitor: Java 25, Spring Boot, PostgreSQL, optional Kafka, server-rendered pages with Thymeleaf and htmx.

## Commands

Building requires JDK 25. Most `app` tests, `spring-boot:run` and compose also require a running Docker.

```sh
./mvnw verify            # everything: all tests, plus coverage in coverage/target/site/jacoco-aggregate
./mvnw spring-boot:run   # web application on localhost:8080 with the dev profile; starts PostgreSQL from compose.yaml

# One test class (or Class#method) in app; -am builds check-engine, which has no such test
./mvnw -pl app -am test -Dtest=MonitorApiTests -Dsurefire.failIfNoSpecifiedTests=false
./mvnw -pl check-engine test -Dtest=HttpCheckerTests

# The whole system from this checkout (app, checker, Kafka, PostgreSQL, Mailpit), and a drive through it
docker compose --profile app up -d --build
scripts/smoke-test.sh
```

- There is no linter. Match the surrounding code: tabs, parenthesised lambda parameters, package-private by default.
- After deleting or renaming tests, run with `clean`: stale classes in `target/` still run.
- Tests never start the real application, and scheduling is off in them. A change to startup, scheduling or wiring between services is only proven by `spring-boot:run` or the smoke test.

## Architecture

Maven modules: `app` (web application, owns the database), `checker` (worker that takes checks from Kafka, no database access and no secrets), `check-engine` (library shared by both: HTTP client, SSRF protection, message format), `coverage` (report only).

### How a check flows

1. `Monitors.claimDue` claims due monitors with `FOR UPDATE SKIP LOCKED`.
2. With `nightjar.checks.transport=local` (default) `CheckScheduler` runs them in the application through the engine's `CheckRunner`. With `kafka`, `CheckDispatcher` sends `CheckRequest`s, a checker's `CheckWorker` runs them, and `CheckReportListener` receives the reports. `CheckerConfiguration` picks one.
3. Both paths end in `CheckHistory.record`, which in one transaction calls `Monitors.recordOutcome` and stores the result. The result is dropped if the monitor no longer matches the `CheckTarget` it was claimed with.
4. `Monitor` (the state machine, and the only JPA entity; everything else uses `JdbcClient`) returns `MonitorEvent`s. `Incidents` turns them into incidents and `IncidentEvent`s, and `Outbox` writes alerts. These listeners are synchronous and `Propagation.MANDATORY`: state, incident and alert commit together.
5. `OutboxSender` delivers later, at least once, with a separate queue per channel.

A new setting that affects what is checked must go through `MonitorSettings`, `Monitor`, `CheckTarget` (including `describes` and the SQL in `claimDue`), `Checks`, and `CheckRequest`. Messages between versions must stay readable: unknown fields are ignored, so new fields must be optional.

### Modules inside `app`

Packages directly under `dev.nightjar` are Spring Modulith modules, and `ModularityTests` fails on cycles or on access to internals. Dependencies point one way: `common` (small helpers) ← `web` ← `user` ← `monitor` ← `incident`, `checker`, `stats` ← `notification` (uses `incident`), `statuspage` (uses `incident`, `stats`). Only `checker` and `notification` use the engine.

Modules reach each other through a few public types (`Monitors`, `CurrentUser`, `UserTimeZones`) and events. Each renders its own page fragments; the monitor page loads the others' fragments by URL through htmx, not through Java calls.

### Web layer

- REST controllers (`*Controller`, under `/api/v1`) answer errors as problem details. Page controllers (`*Pages`) use `@PageController`, which renders errors as HTML. Pages and API share the services.
- There are separate security filter chains: actuator, API tokens (stateless, `/api/**` only), public status pages (`PublicPageSecurity`: no session, no cookies, cacheable) and the session chain for the rest.
- The CSP forbids inline scripts and styles, and htmx has eval disabled. Page behaviour goes in `static/js/app.js`, styles in `static/css/app.css`.
- htmx stays on 2.x: version 4 renames events that `app.js` relies on, including the one that adds the CSRF header.

### Rules that are easy to break

- Any request to an address a user chose goes through the engine (`HttpChecker`, `GuardedHttpClient`), which checks the IP when connecting. Never use a plain HTTP client for it.
- Uptime counts watched time only. Each check result has a `covers_until`; gaps (pauses, our own downtime) count neither for nor against a site. See `docs/uptime.md`.
- Take the time from the injected `Clock`. Store UTC, converting with `SqlTime`; days and alert texts use the owner's zone from `UserTimeZones`.
- Several instances may run at once: coordinate through PostgreSQL, not in memory.
- The schema belongs to Flyway (`ddl-auto: validate`). Add a new `V<n>__*.sql` and never edit an existing one. Enum-like columns have CHECK constraints that need extending with the enum.
- Actuator is on port 8081, which must stay unpublished. The main port has only `/livez` and `/readyz`.

## Tests

- Integration tests import `TestcontainersConfiguration` and call jobs directly. `@WithUser` signs in a user that exists in the database.
- For CSRF use `Xsrf.xsrf()`, not Spring Security's `csrf()`, which replaces the token repository in the shared context.
- The status page cache outlives a test's transaction, so use a random slug in each test.
- `BrowserTests` drives the pages in headless Chromium through Playwright and is the only test that runs their JavaScript. The first run downloads the browser.

## Documentation and commits

- `docs/` describes behaviour in detail (architecture, alerts, uptime, security, API, operations). Update the matching page along with a change in behaviour.
- `docs/decisions/` holds the architecture decision records. A changed decision gets a new record that supersedes the old one.
- Commits follow Conventional Commits, with the module as scope: `feat(monitor): …`.
- Keep commits small: each makes exactly one change, which its subject names in full. Never bundle unrelated changes. Split larger work into refactoring, feature and docs commits, each passing the tests.
- `main` takes changes only through pull requests on GitHub: work on a branch and open one.
- Pushing a `v*.*.*` tag publishes a release with Docker images (`.github/workflows/release.yml`). The version is set in every `pom.xml`.
