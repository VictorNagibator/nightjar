# Outages, uptime and status pages

What Nightjar counts as an outage, how it measures uptime, and what a public status
page shows.

## Outages and alerts

- A monitor goes down after three failures in a row, rechecked every 15 seconds, and
  recovers on the first success. The incident starts at the first failure.
- If a check gets no response and the control hosts are unreachable too, the fault is
  on our side and the result is discarded (`nightjar.checker.control-hosts`).
- Pausing, resuming or retargeting a monitor cancels its open incident without an alert.
- Alerts are written to an outbox in the transaction that changes the incident, then
  sent with retries. Delivery is at least once, and a recovery never overtakes the
  outage it ends ([ADR 2](decisions/0002-send-alerts-through-an-outbox.md)). Setting
  up the bot is described in [Running Nightjar](operations.md#telegram).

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
