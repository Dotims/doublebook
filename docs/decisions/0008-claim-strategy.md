# 0008. How a hold claims its seats

Date: 2026-12-23. Status: accepted.

## Context

Claiming a seat is the step that must not go wrong. There are several textbook ways to do it, and most of them are correct if used with care. They differ in what a refused request costs, how they behave when hundreds of buyers want the same seat, and what they depend on.

At the start of a sale most requests are refusals. The cost of saying no decides how much of the machine is left for the buyers who get a yes.

[The comparison](../reports/2026-12-23-claim-strategies.md) runs 9 variants inside the same service. It was measured on a busy machine, so this decision uses its counts and none of its timings.

## Decision

1. The guarded `UPDATE` decides who gets a seat, as before. Its `WHERE` clause accepts a seat only if it is free or its deadline has passed. PostgreSQL evaluates that condition again on the newest version of the row after waiting for a lock, so 2 transactions cannot both pass it. This holds at the default isolation level.
2. The seat rows are still locked in seat order first ([decision 0004](0004-lock-order.md)). It costs 1 round trip.
3. A request is now checked before its transaction starts. One read returns what the service has to know about the event and which of the wanted seats are taken. If any of them is, the buyer gets the refusal at once and nothing is written. The read decides nothing else: whoever passes it still has to pass the guard.

The third point is the change. In the comparison the early read cut a refusal from 6 round trips to 1, from 1.22 KB of write-ahead log to 0.01 KB, and from 1,913 to 189 microseconds of CPU time in the database. The service already read the event before every transaction, so the check replaces that read and a successful hold needs no extra round trip.

The early answer is given only when the full path would have given the same one. A repeated request must get its original answer, a buyer who already holds seats is told so, and an unknown buyer gets a 401. The read checks for these cases in the same statement, on the same snapshot.

## Rejected

- `SELECT ... FOR UPDATE` with a check in Java. It is correct and costs as much as the guard. The rule then lives in Java code between 2 statements, where a later change can break it without anything failing.
- Optimistic versions. Correct, and no cheaper. In the race for 1 seat it retried 838 times in 6,000 requests, because a stale version says that something changed and does not say whether the seat is still free.
- A unique row per claimed seat. Correct and slightly cheaper for a successful hold. The state of a seat would be split between 2 tables, and every reader would have to join them.
- `SERIALIZABLE` without a guard. Correct, but it needed 6,366 retries for the 3 simulated sale starts.
- A lock in Redis with a fencing token. It took more load off PostgreSQL than anything else, and it stays the first candidate if refusals ever become the bottleneck. It also brings a second system that has to agree with the first. The lock would expire on the Redis clock while the hold ends on the database clock, and after a Redis restart without its data every seat looks free there. The guard would still be needed, so the sale would gain speed and no safety.

## Consequences

- A refusal can be based on a seat that is released a moment later. That was already true for the full path, because the answer travels to the buyer either way.
- The condition for an available seat appears in the early read and in the guard. Both use the same piece of SQL.
- When the machine is quiet, `make bench` repeats the comparison with timings that can be published.
