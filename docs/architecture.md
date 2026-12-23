# Architecture

## Deployables

| Name | Owns | Why it is separate |
| --- | --- | --- |
| `core` | The PostgreSQL schema: seats, holds, purchases, tickets, events. | Strong consistency. It is the only writer of sale state. |
| `auditor` | Its own `audit` schema with findings and frozen evidence. | It judges the core, so it shares no code with it and reads its tables through a read-only database role. Its failure must never stop a sale. |
| `payment-sim` (stage 3) | The provider ledger. | A payment provider is external by nature, and this one misbehaves on purpose. |
| `edge` (stage 2) | Nothing durable. Waiting room state lives in Redis. | Public entry point: wire log, live seat map, limits, kill switch, waiting room. Stateless and connection heavy, where the core is transaction heavy. |
| `attacker` | Nothing. | A client. It runs the attack scenarios once from the command line or forever as the bot. |

The waiting room and the live map share one deployable because they have the same profile: many open connections, no database, answers that may be slightly stale. If measurements show that one starves the other, the roles can be split by configuration.

## Data flow in stage 1

```mermaid
flowchart LR
  attacker[attacker CLI] -->|HTTP| core
  core -->|one transaction: state + event row| pg[(PostgreSQL 19)]
  auditor -->|read-only SQL: state checks, event feed| pg
  auditor -->|findings, frozen evidence| audit[(schema audit)]
  attacker -->|verdict| auditor
```

## Rules of the sale path

- Every deadline is written and compared with `db_now()` inside SQL. Application clocks are never consulted.
- A seat changes state only through a guarded `UPDATE` on its row. The guard, and not an earlier read, decides who wins.
- Every writer locks seat rows in ascending seat number before changing them, so holds of several seats cannot deadlock each other.
- A request for a seat that is already taken is refused by 1 read, before its transaction starts. That read can only refuse. It never grants a seat ([decision 0008](decisions/0008-claim-strategy.md)).
- A state change and its event row commit in one transaction. Each event carries the seat's new version, so a reader can detect a missing event.
- No transaction stays open across a network call.

## How long data lives

A public sale stays open for a day, an event made for attacks for 15 minutes. After closing, an event takes no new holds. When its last hold must have ended, 1 statement deletes it with its seats, tickets and history, and the auditor forgets its seats. Buyers go when their session has expired and nothing refers to them. Stored violations and their evidence stay ([decision 0009](decisions/0009-event-lifetime.md)).

## How the auditor reads events without missing any

Event ids are assigned before commit, so reading "ids greater than the last one seen" can skip a row that commits late. Each event row stores its transaction id. The auditor asks PostgreSQL for the oldest transaction still running and reads only events below that horizon, a page at a time, in the order of transaction id and event id. Events of one seat are put back in order by seat version.

## Ports on the host

| Port | Use |
| --- | --- |
| 18080 | edge (stage 2) |
| 18081 | core |
| 18082 | auditor |
| 18083 | payment-sim (stage 3) |
| 18432 | PostgreSQL |
| 18000 | web dev server (stage 2) |
