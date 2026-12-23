# 0007. How the auditor reads events without losing any

Date: 2026-12-23. Status: accepted.

## Context

The auditor replays every seat event through its own model. It has to see each event exactly once and know the order of events for a seat.

Reading `WHERE id > last_seen` loses rows. An id is assigned when a row is inserted, and the row becomes visible when its transaction commits. A transaction that took id 10 can commit after the reader has already seen id 11 and moved on.

## Decision

- Every event row stores the id of the transaction that wrote it (`txid`, type `xid8`, default `pg_current_xact_id()`).
- On each poll the auditor asks PostgreSQL for `pg_snapshot_xmin(pg_current_snapshot())`. Every transaction below that id has finished. The auditor reads the events below it in the order of `txid` and `id`, 5,000 at a time, starting after the last one it has read.
- That position lives in memory only. A restarted auditor reads the whole history again, so its verdict rests on what it has checked itself ([incident 0004](../incidents/0004-auditor-out-of-memory-on-restart.md)).
- The order across transactions is not needed. Each event carries the new version of its seat, and the auditor applies a seat's events in version order.
- If the next version of a seat does not arrive within 10 seconds, the auditor reports itself as blind. It does not report "0 violations" for events it could not order (invariant I12).

## Rejected

- Polling by id with a fixed delay. It works until one transaction takes longer than the delay.
- `LISTEN` and `NOTIFY`. Notifications sent while the auditor is disconnected are lost, so a second mechanism would be needed for catching up anyway.
- A logical replication slot. It delivers changes in commit order and loses nothing, but it needs the replication privilege, and a stopped auditor would make the server keep write-ahead log without limit. It remains an option if polling ever becomes a bottleneck.

## Consequences

- A long transaction anywhere in the database holds the horizon back and delays the audit of everything behind it. The auditor measures that delay as the age of the oldest committed event it may not read yet and shows it in its status as `feedLagSeconds`. Once the delay exceeds the same 10 seconds, the auditor reports itself as blind.
- The same rule gives the outbox relay planned for stage 2 a safe order for publishing to Kafka.
