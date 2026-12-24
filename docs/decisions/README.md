# Decisions

Each record has the context, the decision, the alternatives that were rejected and what follows from it.

| # | Decision |
| --- | --- |
| [0001](0001-stack-and-versions.md) | Stack and versions |
| [0002](0002-service-boundaries.md) | Service boundaries |
| [0003](0003-database-clock-and-clock-free-safety.md) | One clock, and safety that does not need it |
| [0004](0004-lock-order.md) | Lock order on the sale path |
| [0005](0005-session-tokens.md) | Session tokens without a security framework |
| [0006](0006-idempotency.md) | Idempotency keys stored with the effect |
| [0007](0007-auditor-event-feed.md) | How the auditor reads events without losing any |
| [0008](0008-claim-strategy.md) | How a hold claims its seats, chosen after [comparing 9 ways](../reports/2026-12-23-claim-strategies.md) |
| [0009](0009-event-lifetime.md) | When a sale closes and when its data is deleted |
| [0010](0010-outbox-and-broker.md) | How seat events leave the core |
| [0011](0011-edge.md) | One public service, and a record kept outside the core |
| [0012](0012-answers-compared-with-the-database.md) | What visitors were told is compared with the database |
| [0013](0013-payments.md) | Taking money through a provider that may fail at any step |
| [0014](0014-tickets-compared-with-money.md) | Tickets are compared with the provider's own ledger |
| [0015](0015-random-orders-histories-and-faults.md) | Random orders, histories of buyers and faults as tests |
| [0016](0016-time-limits.md) | Every wait for the database ends by itself |
| [0017](0017-description-of-the-api.md) | The public API is described by hand, and tests hold it to the description |
