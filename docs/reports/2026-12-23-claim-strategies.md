# Nine ways to claim a seat

Measured on 2026-12-23 for [decision 0008](../decisions/0008-claim-strategy.md). Raw data: [runs.csv](2026-12-23-claim-strategies/runs.csv), [all tables](2026-12-23-claim-strategies/summary.md), [environment](2026-12-23-claim-strategies/environment.txt).

The timings are preliminary. The laptop was busy with other work: other programs used 90% of all CPU time in the median run, and between 71% and 98% overall. The latencies and rates in the raw data show an order of magnitude at best, so this page does not quote them. The counts per request hardly depend on the load, and the decision rests on those: round trips, write-ahead log, CPU time inside the stores, retries and double claims.

## What was compared

Every strategy runs inside the real `HoldService`: the same idempotency record, hold row, event row and transaction. Only the step that claims the seats differs.

| Strategy | How it claims seats |
| --- | --- |
| `lock-and-guard` | Locks the seat rows in seat order, then runs one `UPDATE` whose `WHERE` clause accepts only available seats. This was the code of the core on that day. |
| `look-first` | The same, after 1 read without a lock that turns away requests for seats that are already taken. |
| `guard-only` | The guarded `UPDATE` without the ordered locks before it. |
| `lock-then-check` | `SELECT ... FOR UPDATE`, a check in Java, then an `UPDATE` without a guard. |
| `optimistic` | Reads row versions without a lock and writes only if none of them has moved. Otherwise it starts over. |
| `unique-row` | One row per claimed seat in a separate table. The primary key decides who was first. |
| `serializable` | Reads and then writes with no guard at all, at isolation level `SERIALIZABLE`. PostgreSQL aborts conflicting transactions, and the client retries. |
| `redis-fenced` | A lock per seat in Redis with a fencing token that PostgreSQL checks, plus the guard. |
| `broken` | The same code as `serializable` at the default isolation level. It is wrong on purpose and shows that the count of double claims works. |

There are 4 situations: 16 clients who never meet (`no-contention`), 100 clients who all want the same free seat (`one-seat`), 200 clients who buy pairs among the best free seats until 1,000 seats are gone (`sale-start`), and 100 clients who keep asking for a seat that is already held while 8 others buy free ones (`taken-seat`).

## Results

Cost of 1 request when almost everyone is refused. Medians of 3 repetitions.

| Strategy | Round trips to PostgreSQL | Write-ahead log | CPU time in PostgreSQL and Redis |
| --- | --- | --- | --- |
| `lock-and-guard` | 6.1 | 1.22 KB | 1,913 us |
| `look-first` | 1.0 | 0.01 KB | 189 us |
| `guard-only` | 5.0 | 1.15 KB | 1,363 us |
| `lock-then-check` | 5.1 | 1.25 KB | 1,552 us |
| `optimistic` | 5.1 | 1.10 KB | 1,266 us |
| `unique-row` | 5.0 | 1.19 KB | 1,662 us |
| `serializable` | 5.0 | 1.12 KB | 1,316 us |
| `redis-fenced` | 0.2 | 0.05 KB | 76 us |

Situation: `taken-seat`. The first column does not include calls to Redis.

What happens in a race. Totals of 3 repetitions, 1 for `broken`.

| Strategy | Retries, `one-seat` | Retries, `sale-start` | Double claims, all situations | Requests, all situations |
| --- | --- | --- | --- | --- |
| `lock-and-guard` | 0 | 0 | 0 | 10,515 |
| `look-first` | 0 | 0 | 0 | 19,118 |
| `guard-only` | 0 | 0 | 0 | 11,546 |
| `lock-then-check` | 0 | 0 | 0 | 11,109 |
| `optimistic` | 838 | 258 | 0 | 11,269 |
| `unique-row` | 0 | 0 | 0 | 10,738 |
| `serializable` | 885 | 6,366 | 0 | 11,937 |
| `redis-fenced` | 0 | 0 | 0 | 29,784 |
| `broken` | 0 | 0 | 354 | 3,954 |

No run recorded a deadlock. A successful hold took 6 to 8 round trips and about 2 KB of write-ahead log with every strategy.

## What the numbers say

- A refused request is almost as expensive as a successful one unless something stops it early. The strategies without a first look insert an idempotency record and a hold row and then roll both back.
- One read before the transaction removes that cost. In `taken-seat` a refusal used 1 round trip where `lock-and-guard` used 6, and about a tenth of the CPU time.
- Redis takes the most work away from PostgreSQL.
- `SERIALIZABLE` pays for its missing guard with retries. In `sale-start` it needed 6,366 of them, and a request took 12.4 round trips.
- Zero double claims in these runs is no proof that a strategy is correct. The argument for the guard is in the decision record.

## Repeat it

```sh
make bench                                      # about 10 minutes, writes to build/bench
make bench BENCH_ARGS="--reps 1 --seconds 0.3"  # a short run
```

It needs Docker and starts its own PostgreSQL (port 18433) and Redis (port 18379).
