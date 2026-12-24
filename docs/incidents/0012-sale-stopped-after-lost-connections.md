# 0012: lost connections to the database stopped the sale for good

- Date: 2026-12-24
- Where: `core` (the settings of its connections to the database, and `OutboxRelay`), `auditor` (the same settings)
- Effect: When the network dropped the connections between the core and the database without closing them, the core stopped answering and stayed like that until somebody restarted it. The relay could stop publishing changes of seats in the same way, and the auditor could stop checking. No rule of the sale was broken, because nothing was sold at all. No running stack has seen this. A fault test produced it.

## How it was found

The fault tests break one thing for 2.5 seconds while 16 buyers fight over 12 seats, and expect the sale to work again by itself. One of the faults makes every open connection to the database vanish. Neither side is told, and whatever is sent into such a connection goes nowhere. A firewall that forgets a connection has this effect, and so has a machine that loses power.

On the code of `main` the test failed:

```
[FAILED] FaultTest [5] fault = DATABASE_CONNECTIONS_LOST
    java.lang.AssertionError: 
    Expecting empty but was: ["a buyer never got an answer"]
```

The buyers of the test wait 120 seconds for an answer. 8 minutes after the fault the core still had not answered anybody. A thread dump showed 16 threads waiting in the PostgreSQL driver for an answer, and the pool of the core has 16 connections:

| Waiting in | Threads |
| --- | --- |
| `GuardedSeatClaimer.claim` | 6 |
| `GuardedSeatClaimer.look` | 3 |
| `HoldService.create`, `GuardedSeatExtender.extend`, `SeatFreer.free`, `Settlement.lock`, `PurchaseQueries.purchase`, `SaleQueries.tickets`, `Catalog.event` | 1 each |

The database knew nothing of it. 8 minutes and 15 seconds after the fault, `pg_stat_activity` listed these sessions of the core:

| State | Sessions |
| --- | --- |
| idle | 14 |
| active, since the fault | 8 |
| idle in transaction, since the fault | 1 |

There were 9 transaction locks. One session had been left in the middle of a transaction and kept what it had locked, and the statements behind it could not end.

## Cause

Nothing on the way had a time limit.

- The driver waits for an answer as long as it takes. Its `socketTimeout` is 0 by default, which means disabled ([documentation](https://jdbc.postgresql.org/documentation/use/)). A thread that had sent a statement into a lost connection waited for good, and so did its connection of the pool.
- The server did not learn that its clients were gone, so it kept the transaction that one of them had left open, with its locks. `idle_in_transaction_session_timeout` and `lock_timeout` are both 0 by default ([documentation](https://www.postgresql.org/docs/19/runtime-config-client.html)). New requests on new connections waited behind those locks without end.
- The relay is the leader as long as its session holds an advisory lock. The lost session stayed on the server together with the lock. The relay connected again and was never the leader again.
- The auditor reads the database in a loop with the same driver. A statement that was on its way when the connection vanished stopped the loop.

## Fix

Every wait for the database now ends by itself. [Decision 0016](../decisions/0016-time-limits.md) has the numbers and their order. In short:

- The server ends a transaction that has been idle for 5 seconds, and its locks go with it.
- A statement of the core waits for a lock for 7 seconds at most.
- The driver gives up on an answer after 10 seconds in the core and after 20 in the auditor. The pool then opens a new connection.
- The relay tells the server to end its leading session after 15 seconds of silence.
- A request that ran into one of these limits is answered `503 UNAVAILABLE` with `Retry-After: 1`. It can be repeated with the same `Idempotency-Key`, and the page does that by itself.

## Regression tests

- `FaultTest`, case `DATABASE_CONNECTIONS_LOST`. The fault now comes at a moment when the core, the relay and the auditor each have a statement on its way. The test was also run with single limits taken out again, to see that each of them is needed. Without the limit of the relay, the changes of seats made after the fault never reached the topic `seat-events`:

  ```
  [FAILED] FaultTest [5] fault = DATABASE_CONNECTIONS_LOST
      java.lang.AssertionError: 
      Expecting empty but was: ["10:10",
          "10:11",
  ```

  With the settings that the auditor has on `main`:

  ```
  [FAILED] FaultTest [5] fault = DATABASE_CONNECTIONS_LOST
      org.opentest4j.AssertionFailedError: [why the running auditor has no verdict] 
      expected: null
       but was: "it has not read every event of the attack"
  ```

- `ApiContractTest.requestWithoutAnAnswerFromTheDatabaseCanBeRepeated`: a seat is locked by somebody else, the request gets a 503, and the same key succeeds once the lock is gone.
- `ApiContractTest.seatLockedByAnAbandonedTransactionIsFreeAgainInTime`: a transaction of the core itself is left open on a seat, and the next buyer gets the seat without an error.

## What is left

Sessions that were idle outside a transaction when the connections vanished stay on the server until TCP gives up on them. They hold no locks. They do count against the server's limit of connections.
