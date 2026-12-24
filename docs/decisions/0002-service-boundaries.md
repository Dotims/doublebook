# 0002. Service boundaries

Date: 2026-12-23. Status: accepted.

## Context

More services make a portfolio project look bigger and make it worse. A boundary is drawn only where consistency, scaling or failure behavior differ.

## Decision

Five deployables: `core`, `auditor`, `payment-sim`, `edge`, `attacker`. The table in [architecture.md](../architecture.md) gives the reason for each.

## Rejected

- One application. The auditor cannot be independent inside the process it judges, and a payment provider is a third party in real life.
- Separate waiting room and live map services. Both hold many connections, use no database and may answer slightly stale. One deployable costs less memory, and the roles can be split by configuration if load tests show a reason. Neither the waiting room nor a load test is built.
- Shared domain library between `core` and `auditor`. A shared class would carry the same bug to both sides. The contract between them is the event format and the table layout. The auditor has its own small model of a seat.

## Consequences

The auditor duplicates a little knowledge about the schema. A schema change in the core that the auditor does not understand shows up as a failing judge test, which is the intended alarm.
