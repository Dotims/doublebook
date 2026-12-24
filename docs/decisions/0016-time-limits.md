# 0016. Every wait for the database ends by itself

Date: 2026-12-24. Status: accepted.

## Context

A fault test made every open connection to the database vanish without closing it, and the core never answered again ([incident 0012](../incidents/0012-sale-stopped-after-lost-connections.md)). Three waits had no end:

- a thread of the core waiting for the answer to a statement,
- a statement waiting for a lock that an abandoned transaction held,
- the server waiting for the next word of a client that was gone.

The defaults do not help. The driver's `socketTimeout` is 0, which disables it ([pgjdbc](https://jdbc.postgresql.org/documentation/use/)). In PostgreSQL `lock_timeout`, `idle_in_transaction_session_timeout` and `idle_session_timeout` are 0 as well ([client settings](https://www.postgresql.org/docs/19/runtime-config-client.html)). HikariCP waits 30 seconds for a free connection and 5 seconds for the test of an idle one ([README](https://github.com/brettwooldridge/HikariCP)).

## Decision

Each wait gets a limit, and the limits are in an order.

| What ends | After | Where it is set |
| --- | --- | --- |
| A transaction that sits idle. The server ends the session, and its locks are free. | 5 s | `idle_in_transaction_session_timeout`, in the connection options of the core and of the auditor |
| A statement of the core that waits for a lock | 7 s | `lock_timeout`, in the connection options of the core |
| The wait for an answer from the database. The driver closes the connection, and the pool opens another one. | 10 s in the core, 20 s in the auditor | `socketTimeout` of the driver |
| The relay's leading session, if the server has heard nothing from it | 15 s | `idle_session_timeout`, set by the relay on that one session |
| The edge's wait for the core, which was there before | 20 s | `edge` |
| The wait for a free connection of the pool | 5 s | `connection-timeout` of HikariCP |
| The test of an idle connection | 1 s | `validation-timeout` of HikariCP |

Why this order:

- 5 before 7. A buyer who waits behind an abandoned transaction gets the seat when the server ends that transaction. With one number for both, the buyer would get an error at the same moment.
- 7 before 10. A statement that waits for a lock is told so by the database. The driver's limit then only fires when the database says nothing at all.
- 10 before 20. The core usually answers before the edge gives up on it. If it does not, the edge's own answer tells the buyer the same thing.
- 15 after 10. The relay may wait 10 seconds for the broker ([decision 0010](0010-outbox-and-broker.md)) and says nothing to the database meanwhile. Its session has to outlive that.

A request that runs into a limit is answered `503` with the code `UNAVAILABLE` and `Retry-After: 1`. The core cannot say whether the request took effect. The key of the request makes a repeat safe ([decision 0006](0006-idempotency.md)): if the first try was committed, the repeat gets its answer, and otherwise it runs as a new request. The page repeats such a request up to 7 times with the same key, with pauses from 250 ms to 4 s, and tells the buyer that it is asking again. It treats a `502` or `503` of the edge the same way.

Only errors that mean "no answer in time" become a 503. Those are the errors Spring raises when it cannot reach the database, cannot begin or end a transaction, or meets a failure that may pass, and the 2 PostgreSQL codes for a lock wait and an idle transaction that ran out of time (`55P03`, `25P03`), which Spring does not sort into any of these. Every other error of the database stays a 500.

Migrations run on a connection of their own without these limits, because a migration may take longer than 10 seconds for good reasons. Spring Boot opens that connection when Flyway has a user of its own in the settings.

## Rejected

- `statement_timeout`. It counts from the arrival of a statement to its end, whatever the statement does. It would cut a long but healthy statement, and it does nothing in the 2 cases of the incident: an idle transaction runs no statement, and a statement sent into a lost connection never arrives.
- `transaction_timeout`. It ends a session that spends too long in one transaction, working or idle. The idle limit is closer to what went wrong and leaves a busy transaction alone.
- TCP keepalive as the main protection. It finds a peer that is gone and says nothing about a database that is there and does not answer. The fault tests put a relay between the services and the database, and both sides keep a healthy TCP connection to that relay, so no test here could show that keepalive works. It remains a sensible addition for a deployment.
- One number for everything. Which limit fires first would be chance, and a buyer who waits behind an abandoned transaction would fail together with it.
- Repeating the request inside the core. The buyer's client has the key and knows whether the seat is still wanted. A repeat inside the core would keep a thread and a connection busy at the moment when both are scarce.

## Consequences

- During such a fault a buyer may wait about 10 seconds, the driver's limit, and has to repeat the request then.
- An abandoned transaction of the core or of the auditor can no longer hold the auditor back for more than 5 seconds ([incident 0003](../incidents/0003-auditor-blind-behind-open-transaction.md)). Somebody else's open transaction still can, and the auditor reports that.
- A statement that needs more than 10 seconds before it answers now fails every time, and one of the auditor after 20 seconds. Nothing in the sale path comes near. The purge of a full hall and a restart of the auditor on a long history have not been measured against these limits.
- After a silent loss, the sessions that were idle outside a transaction stay on the server until TCP gives up on them. They hold no locks and count against the server's limit of connections.
- A buyer in a long queue for one seat row gets a 503 after 7 seconds and has to ask again.

## Tested by

`FaultTest` breaks one thing at a time under a busy sale, among them lost, cut, silent and slow connections to the database (`make faults`). `ApiContractTest` covers the 503 and the seat behind an abandoned transaction. `TimeLimitsTest` reads the limits from the connections themselves and checks that migrations have none.
