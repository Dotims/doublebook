# Architecture

## Deployables

| Name | Owns | Why it is separate |
| --- | --- | --- |
| `core` | The PostgreSQL schema: seats, holds, purchases, tickets, events. | Strong consistency. It is the only writer of sale state. |
| `auditor` | Its own `audit` schema with findings and frozen evidence. | It judges the core, so it shares no code with it and reads its tables through a read-only database role. Its failure must never stop a sale. |
| `payment-sim` | The provider's ledger, an append-only file. | A payment provider is another company. This one misbehaves on request, and its ledger is what the auditor believes about money. |
| `edge` | Nothing durable. The waiting room of stage 4 will keep its state in Redis. | The only public entry point: the page, limits, kill switch, wire log, live seat map, later the waiting room. It holds many open connections, where the core is transaction heavy. |
| `attacker` | Nothing. | A client. It runs the attack scenarios once from the command line, or as a service: the bot, the races that visitors ask for, and a few simulated buyers. |

The waiting room and the live map share one deployable because they have the same profile: many open connections, no database, answers that may be slightly stale. If measurements show that one starves the other, the roles can be split by configuration.

The front end in `web/` is built into static files that the edge serves. It is not a deployable of its own.

## Data flow

```mermaid
flowchart LR
  browser -->|page, API, live map| edge
  attacker[attack service] -->|attacks, with a key that passes the limit| edge
  edge -->|"/api/v1"| core
  edge -->|races on request| attacker
  edge -->|audit status| auditor
  core -->|one transaction: state + event row| pg[(PostgreSQL 19)]
  core -->|orders, questions, refunds| provider[payment-sim]
  provider -->|signed notices, through the public address| edge
  core -->|relay: committed rows, in order| seat[topic seat-events]
  seat --> edge
  edge -->|every write with its answer| wire[topic wire-log]
  wire -->|what visitors were told| auditor
  provider -->|its own ledger| auditor
  auditor -->|read-only SQL: state checks, event feed| pg
  auditor -->|findings, frozen evidence| audit[(schema audit)]
```

## Rules of the sale path

- Every deadline is written and compared with `db_now()` inside SQL. Application clocks are never consulted.
- A seat changes state only through a guarded `UPDATE` on its row. The guard, and not an earlier read, decides who wins.
- Every writer locks seat rows in ascending seat number before changing them, so holds of several seats cannot deadlock each other.
- A request for a seat that is already taken is refused by 1 read, before its transaction starts. That read can only refuse. It never grants a seat ([decision 0008](decisions/0008-claim-strategy.md)).
- A state change and its event row commit in one transaction. Each event carries the seat's new version, so a reader can detect a missing event.
- No transaction stays open across a network call.

## How a purchase gets paid

1. The checkout writes the purchase as PENDING, extends the hold once and commits.
2. A driver inside the core takes the payment, commits, and calls the provider. If the answer is lost or the process dies, the payment becomes due again after a few seconds, and a repeated call moves no money twice.
3. The answer is written in one transaction that also decides. The full price for seats that still belong to the hold becomes tickets. Everything else goes back to the buyer.
4. The provider also sends notices, some of them late, repeated or in the wrong order. A notice only makes the driver ask again ([decision 0013](decisions/0013-payments.md)).

## How a change reaches the seat map

1. The core changes a seat and writes the event row in one statement. Both commit or neither does.
2. The relay inside the core reads committed rows in order and publishes them to Kafka. It moves its cursor after the broker has confirmed them, so a crash repeats events and loses none ([decision 0010](decisions/0010-outbox-and-broker.md)).
3. Every edge instance reads the whole topic. For each event that somebody is looking at, it keeps the newest version of each seat.
4. A browser that connects gets all seats once and then only changes, collected for 100 ms. If the connection breaks, it connects again and gets all seats again ([decision 0011](decisions/0011-edge.md)).

The map can be behind the sale. It never decides anything: a buyer who picks a seat that is already gone gets a refusal from the core.

## How long data lives

A public sale stays open for a day, an event made for attacks for 15 minutes. After closing, an event takes no new holds. When its last hold must have ended, 1 statement deletes it with its seats, tickets and history, and the auditor forgets its seats. Buyers go when their session has expired and nothing refers to them. Stored violations and their evidence stay ([decision 0009](decisions/0009-event-lifetime.md)).

Both Kafka topics are kept for 2 days. The broker deletes whole files and starts a new one every 6 hours, so a record can live up to 6 hours longer.

## How the auditor reads events without missing any

Event ids are assigned before commit, so reading "ids greater than the last one seen" can skip a row that commits late. Each event row stores its transaction id. The auditor asks PostgreSQL for the oldest transaction still running and reads only events below that horizon, a page at a time, in the order of transaction id and event id. Events of one seat are put back in order by seat version.

## How the auditor knows what visitors were told

The edge writes every attempt with its answer to the topic `wire-log`, under a number that grows by 1, and once a second it writes how many there are. The auditor stores the answers that promised something and compares all of them with the core's tables on every run. From the numbers it knows how much it has not seen, and it says so in public. The position in the topic is stored in the same transaction as the answers ([decision 0012](decisions/0012-answers-compared-with-the-database.md)).

## How the auditor knows about money

It asks the provider for its ledger, with a key of its own, and compares every purchase and every ticket with it. The core's own records about payments are not used. Ledger and database cannot be read at one instant, so a difference counts only if it is still there after the ledger has been read again to its end ([decision 0014](decisions/0014-tickets-compared-with-money.md)).

## Ports on the host

| Port | Use |
| --- | --- |
| 18080 | edge: the page and the public API |
| 18089 | edge, management: health and the kill switch |
| 18432 | PostgreSQL |
| 18000 | web dev server (`npm run dev` in `web/`) |

Every port is bound to 127.0.0.1. In a public deployment only 18080 would be reachable from outside. The core, the auditor, the payment provider, the broker and the attack service have no port on the host. A request that went around the edge would be missing from the evidence, and the auditor would report its session as one that nobody was given.
