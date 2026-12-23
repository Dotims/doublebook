# 0003: the auditor did not notice that it had stopped seeing events

- Date: 2026-12-23
- Where: `auditor`, `EventFeed` and `Auditor`
- Effect: while any writing transaction stayed open in the database, the auditor received no seat events and still reported fresh checks with `blind: false`. The attack kit would have printed "0 new violations" for events nobody had read. The state queries read the tables directly and kept working. The recorded runs were not affected: each of them read 86 events, which is what the 4 scenarios write.

## What was wrong

The feed reads only events of transactions older than the oldest one still running ([ADR 0007](../decisions/0007-auditor-event-feed.md)). That rule keeps late commits from being skipped. It also means that one open transaction holds back everything committed after it. The auditor took the empty batch for silence, moved the time of its last check forward and reported that all was well. Invariant I12 forbids exactly that.

## How it was found

An independent review read the feed and described the case. The test sells a seat while another connection keeps a transaction open, then asks the auditor for its status. With the old rule:

```
JudgeTest > auditorIsBlindWhileAnOpenTransactionHidesNewEvents() FAILED
    Expecting value to be true but was false
3 tests completed, 1 failed
```

## Cause

Nothing measured what was waiting above the read limit. "No new events" and "events I may not read yet" looked the same.

## Fix

The feed measures how long the oldest committed event has been waiting above the limit and shows it in the status as `feedLagSeconds`. When the wait exceeds the grace period of 10 seconds, the auditor reports itself blind. The attack kit waits up to 30 seconds for the backlog to clear and otherwise gives no verdict.

A run on the local stack with a transaction held open the whole time printed this and exited with status 3:

```
race-one-seat  held    1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
auditor        no verdict: it has not read every event of the attack
```

The auditor's status at that moment had `"blind":true` and `"feedLagSeconds":33.312`. After the transaction ended, the auditor read the 2 waiting events and the next run got its verdict.

The first version of this fix had a flaw of its own. It moved the read position before it ran the new query, so if that query failed, the batch it had just read was lost until a restart. A review of the change caught this before it was merged. The test for it failed on that version:

```
EventFeedTest > batchIsReadAgainWhenTheLagQueryFails() FAILED
23 tests completed, 1 failed
```

## Regression tests

`JudgeTest` runs the case against the real core. `EventFeedTest` (4 tests on a real PostgreSQL) covers the backlog, the late commit and the failing query. `VerdictTest` covers the attack kit.
