# 5. Send webhooks from the web application

- Status: accepted
- Date: 2026-12-15

## Context

Users can have alerts posted to a webhook, an address they choose. Like a check, that
is a request to a user-chosen URL from our network, which
[ADR 3](0003-checkers-have-no-database-access.md) moved out of the web application
into checkers without credentials.

Webhook requests differ from checks, though:

- They are few: one per user per incident change, not one per monitor per minute.
- They are the last step of the outbox ([ADR 2](0002-send-alerts-through-an-outbox.md)):
  each attempt must end in the database as sent, failed or retried, and they carry
  the user's signing secret.
- They send a body and headers the server builds; the user chooses only the address.

## Decision

The web application sends webhooks itself, from the outbox, through
`GuardedHttpClient` in `check-engine`: the guarded socket and address policy that
checks use, with redirects off, a 10 second deadline, at most 2 connections per
address, and the response body never read.

## Consequences

- One code path for SSRF protection serves both checks and webhooks: a fix to the
  address policy covers both.
- A way around that protection would now reach a process with credentials, which the
  checker split was meant to avoid. The exposure is smaller than for checks: the
  request is a POST of our own JSON, its answer is reduced to a status code that only
  the webhook's owner sees, and no redirect is followed. Monitors, which show latency
  and status for any URL every minute, remain in the checkers.
- Delivery stays simple: the sender claims a row, posts, and records the outcome in
  the same instance, as Telegram and email do.
- Should webhooks ever need the checkers' isolation, the `Delivery` already holds
  everything a request needs, and could travel through Kafka like a `CheckRequest`.

## Alternatives considered

- **Webhooks through the checkers**, as a new Kafka message with a report back. Keeps
  every user-chosen request in the checkers, but makes each alert a round trip through
  the broker, needs Kafka for something that works without it today
  ([ADR 4](0004-kafka-is-optional.md)), and hands the signing secret, or the signature,
  to the checkers anyway.
- **An egress proxy** for the web application's outbound requests. Sound in a
  production network, but a deployment concern, not something the code can ensure;
  it can be added on top.
