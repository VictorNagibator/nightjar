# 2. Send alerts through a transactional outbox

- Status: accepted
- Date: 2026-12-02

## Context

When a monitor goes down or recovers, its owner gets a Telegram message. The incident
and the message must agree: an alert about an incident that was rolled back is a false
alarm, and an incident with no alert is the failure an uptime monitor exists to
prevent.

Telegram is a remote API. It can be slow, rate-limit with `429 Retry-After`, or be
down for minutes. The transaction that applies a check result holds the monitor's
row lock, so it must not wait on the network.

## Decision

Alerts go through an outbox table, `notification_outbox`.

- The incident module publishes `IncidentEvent`s inside the transaction that opens or
  resolves the incident. The notification module listens with
  `Propagation.MANDATORY` and inserts the message text into the outbox in that same
  transaction. A message exists if and only if its incident change was committed.
- A sender polls every second and claims one due message with
  `FOR UPDATE SKIP LOCKED` (as in [0001](0001-claim-due-monitors-with-skip-locked.md)).
  Claiming pushes `next_attempt_at` a minute into the future, a lease: if the sender
  dies, the message becomes due again.
- A message is not claimed while an earlier pending message about the same incident
  exists, so a recovery never overtakes the outage it ends.
- Failures back off exponentially from 5 seconds up to 10 minutes, or as long as
  `Retry-After` says. A `400`, a `403` (the user blocked the bot, which also unlinks
  the chat) or an age of a day marks the message failed for good.
- The text is formatted when the message is stored, so a retry sends exactly what was
  decided at the time.
- `UNIQUE (incident_id, type)` keeps an incident from producing two alerts of a kind.

## Consequences

- Delivery is at least once. If the instance dies between Telegram accepting a message
  and the outbox marking it sent, the lease runs out and the message is sent again.
  Telegram offers no idempotency key, so this duplicate cannot be ruled out; a
  duplicate alert is far better than a lost one.
- Alerts are delayed by up to a second of polling, plus any backoff.
- A Telegram outage delays alerts but does not slow down checks or lose anything.
- Several instances can send at once without sending one message twice.
- The outbox doubles as a delivery log with attempts and the last error, and its
  pending count is exported as a metric.

## Alternatives considered

- **Send in the transaction.** Holds the monitor's lock for a network round trip,
  and a rollback after a successful send leaves an alert about nothing.
- **Send after commit** (`@TransactionalEventListener(AFTER_COMMIT)`). No false alarms,
  but a crash or a Telegram error after commit loses the alert with nothing left to
  retry from.
- **Publish to Kafka.** Writing to the database and to Kafka is two systems without a
  shared transaction, so it needs an outbox anyway; and alerts must work without
  Kafka (see [0004](0004-kafka-is-optional.md)).
