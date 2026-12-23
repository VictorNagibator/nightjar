# Architecture decisions

Short records of decisions that shape Nightjar: what was chosen, what else was on the
table, and what the choice costs. Each record keeps the reasoning of its day; a
decision that changes gets a new record that supersedes the old one.

| # | Decision | Status |
| --- | --- | --- |
| [0001](0001-claim-due-monitors-with-skip-locked.md) | Claim due monitors with `FOR UPDATE SKIP LOCKED` | Accepted |
| [0002](0002-send-alerts-through-an-outbox.md) | Send alerts through a transactional outbox | Accepted |
| [0003](0003-checkers-have-no-database-access.md) | Checker services have no database access | Accepted |
| [0004](0004-kafka-is-optional.md) | Kafka is an optional transport | Accepted |
| [0005](0005-send-webhooks-from-the-application.md) | Send webhooks from the web application | Accepted |
| [0006](0006-retry-lost-checks-within-minutes.md) | Retry lost checks within minutes | Accepted |

The format follows Michael Nygard's: context, decision, consequences, plus the
alternatives that were rejected and why.
