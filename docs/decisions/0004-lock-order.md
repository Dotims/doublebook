# 0004. Lock order on the sale path

Date: 2026-12-23. Status: accepted.

## Context

A hold can cover up to 4 seats. Two buyers who pick overlapping seats in a different order can deadlock if each transaction locks rows in the order it happens to visit them. PostgreSQL would detect the deadlock after `deadlock_timeout` and abort one transaction, which costs a second of latency and an error the buyer did not cause.

## Decision

- Every transaction that changes seats first locks the affected seat rows with `SELECT ... ORDER BY seat_no FOR UPDATE`, then runs the guarded `UPDATE`.
- When a transaction needs a hold row and seat rows, it locks the hold row first. Claiming is the one exception and needs none: it inserts a new hold row and never touches an existing one. Taking over an expired hold leaves the old hold row to the cleanup job for this reason.
- The cleanup job handles one hold per transaction, so each transaction locks the seats of one hold only.

## Rejected

- Relying on deadlock detection and a retry. It works, but it turns a design problem into random latency.
- One multi-row `UPDATE` without the ordered lock. In practice both transactions usually scan the same index in the same order, but nothing guarantees the plan.

## Consequences

The ordered lock costs 1 extra statement, which is 1 of the 6 or 7 round trips of a hold ([measured](../reports/2026-12-23-claim-strategies.md)). In that comparison the variant without the lock never deadlocked, because PostgreSQL chose the index. `SalePathTest` therefore takes the indexes away for one transaction and checks that a hold still waits for its lowest seat before it locks any other. The test fails when the `ORDER BY` or the whole locking query is removed.
