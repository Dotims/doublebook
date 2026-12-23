# 0003. One clock, and safety that does not need it

Date: 2026-12-23. Status: accepted.

## Context

Holds have deadlines. Several application instances may run with clocks that disagree, and a paused process can act on a deadline it read long ago.

## Decision

- Every deadline is written and compared inside SQL with `db_now()`, a one-line function over `clock_timestamp()`. Application code never compares a deadline with its own clock.
- Only claiming a seat reads the clock: a held seat whose deadline has passed counts as free. Selling does not read it. A sale succeeds if the seat row still carries the hold and fails otherwise.

A wrong database clock can therefore end a hold early or late. It cannot produce 2 owners, because ownership changes only through a guarded `UPDATE` on the seat row.

## Rejected

- Deadlines computed in Java. Two instances with skewed clocks would disagree about whether a hold is live.
- Refusing a sale once the deadline has passed. If nobody has taken the seat, the refusal helps no one, and it would make safety depend on time.
- A cleanup job as the only way holds end. A stopped job would then block seats forever. Here the job only keeps the seat map tidy.

## Consequences

`db_now()` is the single seam for time. Tests can replace the function to move time without sleeping, and the fault tests in stage 3 use the same seam to simulate a clock step.
