# Attack kit run, 2026-12-23

One run of the 4 attack scenarios against the local stack. It shows that the real core held and that the auditor agreed. It says nothing about speed: the machine was busy and the stack ran in small containers.

## Setup

| | |
| --- | --- |
| Date | 2026-12-23, 20:02 local time |
| Machine | laptop, Intel Core i7-8850H (6 cores, 12 threads), 31 GB RAM, Linux 7.3.8 |
| Load average at the start | 26.1 (other work was running) |
| Stack | PostgreSQL 19.0 (512 MB, 1.5 CPU), Kafka 4.4.0 (512 MB, 1 CPU), core (512 MB, 2 CPU), auditor (384 MB, 1 CPU), edge (512 MB, 1.5 CPU), attack service (256 MB, 1 CPU) |
| Runtime | Java 25 (Eclipse Temurin), Spring Boot 4.2.1 |
| Attack kit | in a container of its own (256 MB, 1 CPU), through the edge |
| Database | 1 minute old. The bot and a few simulated buyers were using it |
| Code | the tree of the commit that last changed this file |

## Commands

```sh
make up
make attack
```

## Output

```
race-one-seat  held     1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
replay         held     50 copies: 1 distinct holds, 1 distinct purchases, 1 tickets, reused key: 422
steal-hold     held     foreign token answered [404, 404], altered tokens [401, 401, 401, 401, 401, 401], owner bought: true, thief tickets: 0
sweep          held     200 buyers, 40 seats: 40 purchases, 40 tickets on 40 distinct seats
auditor        0 new violations after 1352 attempts (requests read: 1420, seat events checked: 107, last check 0.2 s ago)
```

The kit exited with status 0. It goes through the edge like every visitor and carries a key that lets it pass the limit of requests. The bot kept attacking at the same time.

## Reading it

- `race-one-seat`: 200 buyers asked for the same seat at the same moment. 1 hold was granted and 199 requests got `409 SEATS_TAKEN`. The winner then sent 3 checkouts at once under 3 different idempotency keys, and 1 of them became a purchase.
- `replay`: 50 parallel copies of one request under one idempotency key ended as 1 hold, 1 purchase and 1 ticket. The same key with a different body got `422`.
- `steal-hold`: a second buyer acted on the first buyer's hold twice and got `404` both times. 6 altered tokens got `401`, among them 2 that differ from the real one in a single letter. The owner could still buy, and the second buyer ended with 0 tickets.
- `sweep`: 200 buyers went for an event of 40 seats. It ended with 40 purchases and 40 tickets on 40 distinct seats.
- `auditor`: the kit sent 1352 requests to hold, buy or give back a seat. In that time the auditor read 1420 such requests from the record of the edge, because the bot and the simulated buyers went on as well. The kit's requests produced 86 seat events (2 + 2 + 2 + 80), and 21 more came from the others. The auditor checked all 107, compared every promised hold and ticket with the database and recorded no violation.

The attempt count changes a little from run to run, because in `sweep` each buyer picks random seats and stops after the first purchase.

## Filling the arena

Earlier that day, at 15:29 and before the edge existed, the stack got 130 requests for more events of 400 seats each. The core created 124 of them and answered the other 6 with `429 ARENA_FULL`, at 49,652 of 50,000 seats. After all 128 events had been closed by hand, the next run of the cleanup job deleted them with everything that belonged to them. The auditor went from 43 seats in memory to 0 and recorded no violation, and the arena accepted new events again.

## The other half of the proof

This run shows only that the auditor stayed silent. `make judge` runs the same kind of race against the naive sale path in the `lab` module and requires the auditor to report a double sale.
