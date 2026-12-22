# 6. Retry lost checks within minutes

- Status: accepted; changes one consequence of
  [0001](0001-claim-due-monitors-with-skip-locked.md) and
  [0004](0004-kafka-is-optional.md)
- Date: 2026-12-23

## Context

Claiming a monitor schedules its next check a whole interval ahead, and a claim is at
most once. When no result follows, because the instance died, Kafka was down, our own
network was, or connections to the site's address were all taken, the monitor stays
unchecked until then. With an interval of a minute that is of no consequence. With one of
a day, a restart at the wrong second leaves a site unwatched for a day.

## Decision

A claim schedules the next check after the interval or five minutes, whichever is
shorter. The result, when it is recorded, puts the next check off to the end of the
interval, counted from the start of the check.

## Consequences

- A lost check costs five minutes at most. Monitors with shorter intervals behave as
  before.
- The claim remains the only reservation: no lock, no second table, nothing to clean up.
- Five minutes exceed the longest check (a minute) and the longest wait in Kafka (30
  seconds). A report that takes longer to be stored, such as while the database restarts,
  may find that the monitor was checked again. Both results are true and both count.
- While our network is down, monitors with long intervals are tried every five minutes
  rather than once.

## Alternatives considered

- **Marking checks as under way** and sweeping those without a result. Tells lost from
  slow checks exactly, but writes twice as often and needs a sweeper.
- **Rescheduling where a check is dropped.** Covers the network and connection limits,
  not an instance that dies, and checkers would have to report checks that did not happen.
