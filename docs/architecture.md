# Architecture

## Deployables

| Name | Owns | Why it is separate |
| --- | --- | --- |
| `core` | The PostgreSQL schema: seats, holds, purchases, tickets, events. | Strong consistency. It is the only writer of sale state. |
| `auditor` | Its own `audit` schema with findings and frozen evidence. | It judges the core, so it shares no code with it and reads its tables through a read-only database role. Its failure must never stop a sale. |
| `payment-sim` (stage 3) | The provider ledger. | A payment provider is external by nature, and this one misbehaves on purpose. |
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
  core -->|relay: committed rows, in order| seat[topic seat-events]
  seat --> edge
  edge -->|every write with its answer| wire[topic wire-log]
  auditor -->|read-only SQL: state checks, event feed| pg
  auditor -->|findings, frozen evidence| audit[(schema audit)]
```

The auditor will read `wire-log` next. Until then the topic is written and nobody uses it.

## Rules of the sale path

- Every deadline is written and compared with `db_now()` inside SQL. Application clocks are never consulted.
- A seat changes state only through a guarded `UPDATE` on its row. The guard, and not an earlier read, decides who wins.
- Every writer locks seat rows in ascending seat number before changing them, so holds of several seats cannot deadlock each other.
- A request for a seat that is already taken is refused by 1 read, before its transaction starts. That read can only refuse. It never grants a seat ([decision 0008](decisions/0008-claim-strategy.md)).
- A state change and its event row commit in one transaction. Each event carries the seat's new version, so a reader can detect a missing event.
- No transaction stays open across a network call.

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

## Ports on the host

| Port | Use |
| --- | --- |
| 18080 | edge: the page and the public API |
| 18081 | core |
| 18082 | auditor |
| 18083 | payment-sim (stage 3) |
| 18089 | edge, management: health and the kill switch |
| 18092 | Kafka |
| 18432 | PostgreSQL |
| 18000 | web dev server (`npm run dev` in `web/`) |

Every port is bound to 127.0.0.1. In a public deployment only 18080 would be reachable from outside. The attack service has no port on the host, and the edge passes races on to it.
