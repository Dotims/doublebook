# 0010. Seat events leave the core through an outbox

Date: 2026-12-23. Status: accepted.

## Context

The live seat map has to learn about every change of a seat, and more readers will follow. They must not slow the sale down, and they must not depend on whether the sale remembered to tell them.

The core already writes an event row for every change of a seat, in the same statement as the change. What was missing is a way out of the database.

## Decision

1. The event table is the outbox. A relay inside the core reads committed events in order and publishes them to the Kafka topic `seat-events`. It remembers how far it has got in the table `outbox_cursor`.
2. The relay uses the same rule as the auditor ([decision 0007](0007-auditor-event-feed.md)): it reads only events of transactions older than every transaction still running. An event that commits late is therefore never skipped.
3. The cursor moves after the broker has confirmed a page. If the relay dies in between, the page is sent again. Delivery is at least once, and every consumer has to cope with repeats. That is easy here, because an event carries the version of its seat: a consumer keeps the highest version and drops the rest.
4. Only 1 instance of the core relays at a time. It holds an advisory lock in PostgreSQL on the same connection that reads the events and moves the cursor. An instance that loses its connection loses the lock with it, and it can no longer move the cursor.
5. Messages are keyed by the concert, so everything about one sale is in one partition.
6. The sale never waits for the broker. Without a broker address the core sells tickets and publishes nothing. If the broker is down, events wait in the table.

## Why a broker

One edge instance could read the database itself. Kafka is here for 3 reasons. Every edge instance needs every event, and a topic serves 10 of them without 1 more query. The record of public requests ([decision 0011](0011-edge.md)) needs a place that the core cannot write to. And a public connection never leads to a service that can read the sale's database.

## Rejected

- Publishing from the sale's own transaction. The broker and the database do not commit together. A crash between the 2 either loses an event or announces a sale that never happened.
- `LISTEN` and `NOTIFY` in PostgreSQL. A listener that is away misses the message, so it would need a second way to catch up, and that second way is the relay.
- Change data capture with Debezium. It reads the write-ahead log and needs no relay. It also means Kafka Connect, a replication slot that can fill the disk when nobody reads it, and a JVM of its own on a machine with a memory budget. 200 lines of relay are easier to run and to explain. With more tables to publish the answer would change.
- Exactly-once transactions of Kafka. They cover Kafka on both ends. Here one end is PostgreSQL, so a repeat remains possible and consumers have to handle it anyway.

## Consequences

- The map is behind the sale by the time the relay and the edge take to pass an event on. It may show a seat as free that is already gone. The buyer then gets a refusal from the core, which is always right.
- An open transaction in the core's database holds the relay back together with the auditor. The auditor reports that ([incident 0003](../incidents/0003-auditor-blind-behind-open-transaction.md)).
- The auditor still reads events from the database and not from Kafka. Its evidence must not pass through the relay, which is part of the system it judges.

## Tested by

`OutboxRelayTest` on a real PostgreSQL and a real Kafka: the stream ends in the state of the seat table, a sale goes on while the broker is stopped and nothing is lost, and a crash before the cursor moves sends events twice without any effect on the result.
