# 0013: a clock that was set back made the auditor accuse the core

- Date: 2026-12-24
- Where: `auditor`, `StateAudit`
- Effect: After the clock of the database had been set back, the auditor reported holds that had lost a seat while they were still live (I2). Each of those seats had been taken over after the deadline of the old hold, which is legal, and no seat had 2 owners. On a public instance the counter of violations would have gone up and incident drafts would have been written for nothing. The clock of a running stack has never been set back, so only the test below has seen this.

## How it was found

The fault tests move the clock of the database 5 seconds ahead or back for 2.5 seconds while 16 buyers fight over 12 seats. A running auditor has to agree with what the buyers were told. The first run of both cases failed on the auditor's count of new violations:

```
[FAILED] FaultTest [10] fault = CLOCK_JUMPS_AHEAD
    expected: 0
     but was: 6
[FAILED] FaultTest [11] fault = CLOCK_JUMPS_BACK
    expected: 0
     but was: 2
```

All 8 drafts named the check `state/live-hold-lost-seat`. What the buyers had been told contained no contradiction, and an auditor that started after the run found nothing.

## Cause

The check looked for holds that are active, have their deadline ahead and do not own one of their seats. "Ahead" was read from the clock at the moment of the check.

A hold expires and a second buyer takes its seat a moment later. The row of the old hold stays active until the cleanup job marks it, which takes up to a second. [Decision 0004](../decisions/0004-lock-order.md) explains why the takeover leaves that row alone. If the clock goes back within that second, the deadline of the old hold lies ahead again. To the check this looked like a live hold whose seat somebody else had.

## Fix

Whether a takeover was legal is decided by the clock of the moment it happened. Every change of a seat is written down with the time the database had then. The check now leaves out a hold if its seat was given to another hold at or after the deadline. A seat that changes hands before the deadline is reported as before, whatever the clock does afterwards.

## Regression tests

- `AuditorChecksTest.clockThatWasSetBackDoesNotBringAnOldHoldToLife` writes the rows of a takeover 1 second after the deadline and reads them by a clock that is a minute behind. On the old query:

  ```
  [FAILED] AuditorChecksTest clockThatWasSetBackDoesNotBringAnOldHoldToLife()
      Expecting empty but was: [Finding[invariant=I2, checkId=state/live-hold-lost-seat, subject=event 1 seat 1, ...
  ```

- `AuditorChecksTest.seatTakenBeforeTheDeadlineIsAViolationWhateverTheClockDid` writes the same rows with the takeover 1 second before the deadline. The state check and the seat model both report it.
- `FaultTest`, cases `CLOCK_JUMPS_AHEAD` and `CLOCK_JUMPS_BACK`.
