# Attack kit run, 2026-12-23

One run of the 4 attack scenarios against the local stack. It shows that the real core held and that the auditor agreed. It says nothing about speed: the machine was busy and the stack ran in small containers.

## Setup

| | |
| --- | --- |
| Date | 2026-12-23, 15:29 local time |
| Machine | laptop, Intel Core i7-8850H (6 cores, 12 threads), 31 GB RAM, Linux 7.3.8 |
| Load average at the start | 38.7 (other work was running) |
| Stack | PostgreSQL 19.0 (512 MB, 1.5 CPU), core (512 MB, 2 CPU), auditor (384 MB, 1 CPU) |
| Runtime | Java 25 (Eclipse Temurin), Spring Boot 4.2.1 |
| Attack kit | on the host, limited to 4 cores and 3.5 GB of memory |
| Database | new and empty, with the public sale of 5,000 seats that the core opens by itself |
| Code | the tree of the commit that last changed this file |

## Commands

```sh
make up
make attack
```

## Output

```
race-one-seat  held    1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
replay         held    50 copies: 1 distinct holds, 1 distinct purchases, 1 tickets, reused key: 422
steal-hold     held    foreign token answered [404, 404], altered tokens [401, 401, 401, 401, 401, 401], owner bought: true, thief tickets: 0
sweep          held    200 buyers, 40 seats: 40 purchases, 40 tickets on 40 distinct seats
auditor        0 new violations after 1352 attempts (events checked: 86, last check 0.1 s ago)
```

The kit exited with status 0. The logs of the 3 containers had no error and no deadlock report.

## Reading it

- `race-one-seat`: 200 buyers asked for the same seat at the same moment. 1 hold was granted and 199 requests got `409 SEATS_TAKEN`. The winner then sent 3 checkouts at once under 3 different idempotency keys, and 1 of them became a purchase.
- `replay`: 50 parallel copies of one request under one idempotency key ended as 1 hold, 1 purchase and 1 ticket. The same key with a different body got `422`.
- `steal-hold`: a second buyer acted on the first buyer's hold twice and got `404` both times. 6 altered tokens got `401`, among them 2 that differ from the real one in a single letter. The owner could still buy, and the second buyer ended with 0 tickets.
- `sweep`: 200 buyers went for an event of 40 seats. It ended with 40 purchases and 40 tickets on 40 distinct seats.
- `auditor`: the kit counted 1352 requests. The auditor checked the 86 seat events they produced (2 + 2 + 2 + 80) and recorded no violation. Its last check was 0.1 s old when the verdict was printed.

The attempt count changes a little from run to run, because in `sweep` each buyer picks random seats and stops after the first purchase.

## Filling the arena

The same stack then got 130 requests for more events of 400 seats each. The core created 124 of them and answered the other 6 with `429 ARENA_FULL`, at 49,652 of 50,000 seats. After all 128 events had been closed by hand, the next run of the cleanup job deleted them with everything that belonged to them. The auditor went from 43 seats in memory to 0 and recorded no violation, and the arena accepted new events again.

## The other half of the proof

This run shows only that the auditor stayed silent. `make judge` runs the same kind of race against the naive sale path in the `lab` module and requires the auditor to report a double sale.
