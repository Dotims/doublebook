# 0015. Random orders, histories and faults as tests

Date: 2026-12-24. Status: accepted.

## Context

The attacks and most of the tests try cases that somebody wrote down. A sale usually breaks in an order of events that nobody listed, or when something outside it fails halfway. Three questions were open:

- Do requests that overlap end as if they had been served one after the other, in every order of their statements?
- Does everything that buyers were told make sense together, judged without looking into the sale?
- Does the sale work again by itself after a part of it has failed?

## Decision

One test for each question.

### Random orders, statement by statement

`InterleavingTest` in `core` lets up to 4 operations overlap on 3 seats that 3 buyers want, on a real PostgreSQL. `Turns` wraps the data source. It stops every piece of work before each statement and each commit, and a random generator picks whose statement runs next. Work that cannot go on because somebody else holds a lock is passed over until it can.

The answers and the tables then have to be what the same operations give one after the other in some order. `SaleModel` says what that is. It has the rules of the [invariants](../spec/invariants.md) and knows neither SQL nor transactions. The clock stands still while the operations overlap.

One run is a new event and a few groups of operations, and the test does 200 runs (`INTERLEAVING_RUNS`). A failure prints the shortest history that still fails and a seed that repeats it (`INTERLEAVING_SEED`).

### What buyers were told, against a model of one seat

`RandomBuyers` in `attacker` hold, release, buy and look at the map at random through the public API. Every answer is written down with the time the request was sent and the time the answer arrived. A request without an answer is repeated with the same key until there is one.

For each seat `SeatHistory` then looks for an order of all answers that a sale serving one request at a time could have given. The order has to respect time: a request that was sent after another one had been answered comes later. If there is no such order, the answers contradict each other.

This check needs nothing but the public API. It runs as the attack `random-crowd` against any instance, and it judges the buyers of the fault tests.

### One fault at a time under a busy sale

`FaultTest` in `lab` starts the core and the auditor as processes of their own, with a real PostgreSQL, a real Kafka and the payment simulator. While 16 buyers fight over 12 seats, one thing breaks for 2.5 seconds:

| Fault | How |
| --- | --- |
| The core or the database is killed | the process or the container is killed and started again |
| The broker is killed | the same |
| The connections to the database are cut, silent, lost or slow | a relay between the services and the database closes them, stops passing bytes, forgets them without a word, or delays what passes |
| The provider is unreachable or silent | the same relay in front of the simulator |
| The database clock jumps 5 seconds ahead or back | `db_now()` is replaced, which is the only clock the sale reads ([decision 0003](0003-database-clock-and-clock-free-safety.md)) |

Afterwards the sale has to give out seats again. Every buyer has an answer, the answers make sense together, no purchase is left open, the topic has every change of a seat, and both the running auditor and a new one find nothing.

The relay is `Cable`, 141 lines in the test code.

## Rejected

- [Jepsen](https://github.com/jepsen-io/jepsen). The idea is taken from it: operations from a generator, a history with the start and the end of each, faults in the middle, and a checker afterwards. Its README describes a Clojure program on a control node that logs into database nodes over SSH. Here there is one database and one build in Java, and the tests run with the same command as all others.
- [Knossos](https://github.com/jepsen-io/knossos) and [Porcupine](https://github.com/anishathalye/porcupine). Both decide whether a history fits a sequential model, the first in Clojure and the second in Go. The model of one seat has 3 states, so the search is 219 lines of Java in `SeatHistory`, and the kit that anybody can run stays a single program.
- [Toxiproxy](https://github.com/Shopify/toxiproxy). Its `timeout` and `latency` do what the relay does for silent and slow connections. It is one more image and one more process, steered over HTTP, for 4 behaviours that fit into one class.
- [Hermitage](https://github.com/ept/hermitage). It tests what the isolation levels of a database really give. That was useful reading about read committed in PostgreSQL. The question here is whether the sale uses the database correctly, which is another test.
- A property testing library. The generator is a seeded `java.util.Random`, and shrinking is a loop that leaves steps out.

## What these tests do not reach

- `Turns` takes turns between statements. What happens inside one statement stays as it is, for example the order in which a claim locks its rows. `SalePathTest.holdLocksItsSeatsInAscendingOrder` checks that order directly.
- To see whether the interleaving test finds real mistakes, 15 mistakes were written into the sale path by hand, one at a time. With the final generator 8 of them were tried, and each was found within 82 of the 200 runs. 6 were not tried again after the generator had changed. 1 was not found: a claim that locks its seats in descending order. This was a single check on 2026-12-24, and its scripts are not in the repository.
- The fault tests run without the edge. The checks of what visitors were told ([decision 0012](0012-answers-compared-with-the-database.md)) read the edge's log, so they have not been tried under faults.
- The relay cannot imitate TCP keepalive, so nothing here says how the services behave with it.
- All runs so far were on a busy laptop. The times that `make faults` writes to `lab/build/faults/report.txt` are no measurement.

## Consequences

- The fault tests found 2 flaws in merged code on their first runs: the sale stopped for good after lost connections ([incident 0012](../incidents/0012-sale-stopped-after-lost-connections.md)), and the auditor raised a false alarm after the clock had been set back ([incident 0013](../incidents/0013-clock-set-back-false-alarm.md)).
- The fault tests take about 6 minutes and need Docker, so they are a task of their own (`make faults`) and not part of the usual test run.
- The attack kit has a 16th attack, and its verdict no longer rests on the auditor alone.

## Tested by

`TurnsTest` shows that the scheduler finds a lost update and a deadlock in a small example and finds them again with the same seed. `SeatHistoryTest` has 13 histories that the checker has to accept or reject. `KitTest.brokenSaleIsFoundOut` runs `race-one-seat` and `random-crowd` against the deliberately broken core, and both have to call it broken.
