# Outages, uptime and status pages

What Nightjar counts as an outage, how it measures uptime, and what a public status
page shows.

## Outages and alerts

- A monitor goes down after three failures in a row, rechecked every 15 seconds, and
  recovers on the first success. The incident starts at the first failure.
- While it is down it is checked every minute, whatever its interval: with a check once a
  day, an outage of minutes would otherwise count as a day of downtime.
- If a check gets no response and the control hosts are unreachable too, the fault is
  on our side and the result is discarded (`nightjar.checker.control-hosts`).
- Waiting for our own per-address connection limit does not count towards a check's
  timeout. A check that waits too long is skipped without a result (see
  [Security](security.md#limits)).
- A response counts as a success when its status is the expected one and, if the
  monitor names them, its body contains the expected text and lacks the forbidden
  one. The latter catches a page that answers 200 with an error message.
- Pausing, resuming or retargeting a monitor cancels its open incident without an alert.
  Changing its texts retargets it.
- Alerts go by Telegram, email or webhook, through an outbox written in the
  transaction that changes the incident. Delivery is at least once, and a recovery
  never overtakes the outage it ends; see [Alerts](alerts.md).

## Maintenance

Planned work goes on the Maintenance page, or through the [API](api.md): a title, a
period and the monitors it concerns.

- The monitors are not checked during it, so it opens no incident and sends no alert.
  Its time is cut out of the uptime statistics and counts neither way, even where an
  earlier check would have covered it.
- They are checked as soon as it ends, whatever their interval.
- An outage confirmed before the maintenance goes on through it, and ends with the first
  success after. One only suspected is forgotten: the checks after the maintenance must
  confirm it by themselves.
- A window starts now or later, never in the past, since statistics of past hours are
  final. It lasts 30 days at most and starts within a year. A user may have 20 running
  or planned (`nightjar.monitors.max-maintenance-windows-per-user`).
- A planned window can be called off and a running one ended early. To change one, call
  it off and plan another.
- Status pages show the monitors as under maintenance, without its title.

## Uptime and history

- Uptime is the share of watched time that the monitor spent outside incidents. Each
  check result covers the time until the next check, or until that one is a minute
  overdue. Time that no result covers was not watched and counts neither way: pauses,
  [maintenance](#maintenance), and the checker's own downtime, including checks discarded because our network was
  down or skipped because of our connection limit.
- Downtime comes from incidents, not from single failed checks: a failure that is not
  confirmed does not count. An incident starts at its first failure, so the time until
  it is confirmed does.
- Every five minutes, hours that ended at least five minutes ago are aggregated into
  hourly statistics. Only checks started within an hour affect it, so the result is
  final. Instances take turns, and after a stop they catch up a day at a time. Hours
  since are computed from the check results on request.
- Check results are kept for 30 days, hourly statistics for 400
  (`nightjar.stats.check-retention`, `nightjar.stats.hourly-retention`), and so are
  incidents, counted from their end, with their updates. Results are never deleted before the hours that they cover are aggregated.

## Status pages

A user can publish up to 10 status pages (`nightjar.status-pages.max-per-user`) at
`/status/{address}`, each showing the monitors they pick, in the order they choose:
name, current state, and uptime by day over 90 days. A monitor's URL is shown only if the owner ticks it;
besides that, only the [updates on incidents](#updates-on-incidents) that the owner
writes.

- Public pages are the same for every visitor. Their own security chain ignores the
  session and sets no cookie, so they carry `Cache-Control: public` and a proxy or CDN
  may keep them.
- Each instance keeps a computed page in memory for a minute
  (`nightjar.status-pages.cache-ttl`) and computes it once however many visitors ask
  at once, so visitors cost no database queries in between. Unknown addresses are
  remembered apart, so that probing them cannot push pages out. An owner's changes show at once on the instance
  that saved them, and within the minute on the others.
- A client network may request 120 public pages a minute per instance
  (`nightjar.status-pages.requests-per-minute`), counted in memory; beyond that the
  answer is 429 with `Retry-After`.
- The page reads monitors through the owner, so a monitor that changed hands drops
  off the page.

### Updates on incidents

The owner of a monitor can write updates on its incidents, from the list of incidents on
the monitor's page or through the [API](api.md), such as what is being done and when the
service should be back.

- Every status page with the monitor shows them, newest first, with the times of the
  incident but never its cause: while it lasts, and for a week after it ended.
- An incident cancelled by a change to the monitor appears as no longer tracked rather
  than over, because the service may still be down.
- An incident without updates is not shown, only its downtime in the uptime by day.
- Updates are plain text of up to 1000 characters, at most 50 for each incident. They
  cannot be edited, but deleted and written again.

## Time zones

Each account has a time zone from the IANA database, such as `Europe/Berlin`: the
browser's at registration, UTC for accounts made before, and any other on the account
page or through the API.

- Days start at midnight in it: in daily uptime, in the 90 days of the account's status
  pages and in the time an alert names. Pages show every time in it, so that a day's
  label matches the day it counts.
- A status page uses its owner's zone and says which, since it is the same for every
  visitor and may be cached.
- Days are built from hourly statistics, each hour counted in the day in which it
  starts. In zones whose offset is a whole number of hours this is exact. Where it is
  not, as in India (+05:30) or Nepal (+05:45), the hour that straddles midnight counts
  for the day before.
- On the days when clocks change, a day has 23 or 25 hours.
- Uptime over the last 24 hours, 7, 30 and 90 days is a rolling window, the same in
  every zone.
