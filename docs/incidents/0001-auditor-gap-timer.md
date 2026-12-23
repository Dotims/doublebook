# 0001: the auditor could report a lost event too early

- Date: 2026-12-23
- Where: `auditor`, `HistoryAudit`
- Effect: a possible false `history/missing-event` violation (I12). No run triggered it, and no invariant of the sale was involved.

## What was wrong

The auditor replays each seat's events in version order. When an event arrives before its predecessor, the seat has a gap. A gap that stays open longer than the grace period (10 s) means an event was lost, and the auditor reports it.

The timer for the grace period was stored per seat and cleared only when the periodic check found the seat with nothing waiting. If one gap closed and another opened between two checks, the check saw a seat that was still waiting and kept the old timer, so the second gap was measured from the start of the first. A seat that was inside some gap at every check for more than 10 s would have been reported, although each single gap had closed in time.

## How it was found

A unit test written for `HistoryAudit`, `laterGapOnTheSameSeatGetsItsOwnGracePeriod`, failed on its first run:

```
HistoryAuditTest > laterGapOnTheSameSeatGetsItsOwnGracePeriod() FAILED
    java.lang.AssertionError:
    Expecting empty but was: [Finding[invariant=I12, checkId=history/missing-event, subject=event 1 seat 1, eventId=1, seatNo=1, message=Seat version 3 never arrived, ...
19 tests completed, 1 failed
```

The test opens a gap, lets the check see it, closes it, and opens a second gap 11 s after the first. The second gap was reported the first time the check saw it.

The attack kit and `JudgeTest` never hit this. The auditor checks every second, so it takes a seat whose events keep arriving out of order for 10 s.

## Cause

The timestamp belonged to the seat. Nothing linked it to the version that was missing, so it survived the gap it was started for.

## Fix

`HistoryAudit` clears the timer whenever it applies an event to the seat. The missing version has changed at that point, so the next check starts a new timer.

## Regression test

`HistoryAuditTest.laterGapOnTheSameSeatGetsItsOwnGracePeriod`. Two neighbours pin what had to stay: `gapOlderThanTheGracePeriodBreaksI12` and `gapThatClosesInTimeIsForgotten`.
