# 0004: the auditor could not restart on a long history

- Date: 2026-12-23
- Where: `auditor`, `EventFeed`
- Effect: with 300,000 events in the database the auditor ran out of memory at every start, so a restart would have left the sale without a judge. The attack kit would have refused to give a verdict in that state. No recorded run was affected: a full run of the kit writes 86 events.

## What was wrong

The auditor keeps its position in memory and starts from the first event after a restart. It asked for everything above its position in a single query, and the driver loaded the whole answer into memory. In normal operation that is a handful of events per second. After a restart it is the complete history.

## How it was found

An independent review pointed at the query. The proof is a run of the image built from `main` in its usual container (384 MB, of which 60% may be heap) on histories of different length:

| Events in the database | Result |
| --- | --- |
| 100,000 | first check completed |
| 300,000 | `Terminating due to java.lang.OutOfMemoryError: Java heap space` |
| 600,000 | the same |

## Cause

The query was written for the running auditor. Nobody had asked how much it returns on the first call.

## Fix

The feed reads pages of 5,000 events in the order of transaction id and event id, and passes each page through the seat model before it asks for the next one. What stays in memory is the state of each seat, which does not grow with the length of the history.

The same container now reads 600,000 events and completes its first check with a peak of 292 MB for the whole process.

The pages also needed an index that matches their order. With the old index on the transaction id alone, a page in the middle of a transaction with 300,000 events touched 7,118 buffers. With the index on transaction id and event id it touches 154. Migration `V3` replaces one index with the other.

Reading everything again after a restart is kept on purpose. It costs seconds, and it means that a restarted auditor has checked the whole history itself instead of trusting a position it once saved.

## Regression tests

`EventFeedTest` checks that a long history arrives in pages, in order and without repeats, and that a poll that fails between 2 pages continues where it stopped. `AuditorChecksTest` restarts the auditor and expects it to read every event again and to count no violation twice.
