# 0009. A sale closes and is then deleted

Date: 2026-12-23. Status: accepted.

## Context

Anyone can create an event for an attack run, and nothing ever removed one. A short script could have filled the disk, and the auditor keeps every seat it has seen in memory. A public instance should also keep data no longer than it has to.

Deleting is delicate here. A buyer must not lose anything in a sale that is still running, and the auditor has to tell a deleted sale from lost events.

## Decision

1. Every event has a closing time: 24 hours after its creation for a public sale, 15 minutes for an event made for attacks (an arena event). After that it takes no new holds. Existing holds can still be paid or released.
2. An event is deleted when its last hold must have ended, which is the closing time plus the longest possible hold plus 1 minute. One statement deletes the event with its seats, holds, purchases, tickets and history, so no reader sees half of it.
3. When no public sale is open, the core opens the next one.
4. All arena events together may have 50,000 seats. The `INSERT` that creates an event checks this itself. Two requests at the same moment do not see each other's row, so the limit can be exceeded by 1 event per database connection, which is 16 events of up to 400 seats.
5. A buyer is deleted when the session token has expired and no hold refers to the buyer any more. The idempotency records go with the buyer.
6. After each read the auditor forgets the seats of events that no longer exist. The violations and the evidence it has stored are in its own schema and stay.

## Rejected

- Emptying all tables once a day. It would cut off sales that are running, and an arena that is full in the morning would stay full until the night.
- Deleting old rows inside a running event. The history of a seat starts at version 1, and a missing version means a lost event to the auditor.
- A limit per session. Sessions are free, so it would stop nobody. Limits per address belong to the edge service.
- One partition per event, dropped as a whole. The core would have to change the schema while it runs, and its database role should not be allowed to.

## Consequences

- An auditor that is down for longer than an arena event lives never sees the history of that event, and it cannot know that it missed anything. Its status therefore includes the time of its last start.
- A ticket exists as long as its sale. A real shop would move tickets to an archive before deleting anything.
- The closing time is checked by the read before the transaction. A request that passes it in the last moment can create its hold just after closing. The extra minute before the deletion covers that.
