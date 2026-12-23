# 0005: three ways the auditor could miss a violation

- Date: 2026-12-23
- Where: `auditor`, `Auditor`, `ViolationStore` and `SeatModel`
- Effect: a real violation could have been forgotten, counted once instead of twice, or not recognised. No recorded run was affected, because none of them contained a violation.

## What was wrong

1. A finding could be lost. The auditor reads each event once. It kept the illegal events of a check in a local list while the 7 state queries ran. If one of those queries failed, for example on a broken connection, the list was gone, and the feed had already moved past those events.
2. A second break could go uncounted. A violation was identified by its check and its seat. Selling seat 2 twice, and later once more, counted as 1 violation. So did a condition that was repaired and then came back.
3. The seat model did not compare buyers. A ticket issued to someone other than the buyer who held the seat passed as legal. A hold event without a deadline was accepted as well, and the next event on that seat would have stopped the check with an exception.

## How it was found

An independent review of the code. Each case was then written as a test and run against the old code:

```
AuditorChecksTest > findingSurvivesACheckThatFailsHalfway() FAILED
AuditorChecksTest > secondBreakOnTheSameSeatIsCountedAgain() FAILED
AuditorChecksTest > lastingViolationIsCountedOnceAndAgainOnlyWhenItComesBack() FAILED
16 tests completed, 3 failed
```

The 2 new cases in `SeatModelTest` failed too.

## Cause

The first version treated every finding as a state of the database that the next check would see again. That holds for the state queries. It does not hold for events, which are read once.

## Fix

- Illegal events wait in a queue and leave it only after they have been stored.
- A violation is now either an event or a condition. An event is recorded once, under its own id. A condition is opened when a check first reports it and ended when the check no longer does. If it comes back, it is a new violation. `/api/v1/audit/violations` shows the end time as `endedAt`.
- The report draft is written after the violation has been stored, and every check also writes the drafts that are still missing. A crash in between no longer leaves a violation without a draft.
- The seat model compares the buyer of a ticket with the buyer of the hold (I8) and reports a hold without a deadline (I6).

## Regression tests

`AuditorChecksTest` runs the auditor on the real schema with rows written by hand. It covers the cases above and a restart, after which the auditor reads the whole history again and counts nothing twice. It also has at least one act of sabotage for each of the 7 state queries, and each act has to be caught by exactly the checks named in the test.
