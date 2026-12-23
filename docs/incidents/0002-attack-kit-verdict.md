# 0002: the attack kit could report "held" while the core was failing

- Date: 2026-12-23
- Where: `attacker`, `Scenarios` and `Main`
- Effect: a scenario could pass although the core answered with errors. The runs recorded before the fix printed real purchases, and a run with the fixed kit on the same day saw no failed request.

## What was wrong

- `sweep` checked only that no seat was sold twice. If every request failed, nothing was sold, and 0 tickets on 0 seats passed.
- `race-one-seat` and `sweep` treated every refusal alike, so a 500 counted like a lost race.
- The ticket count was the size of the reply body, so an error body with 1 field read as 1 ticket.
- The target check accepted the host name `core`, and a target without a scheme crashed the kit.

## How it was found

An independent review read the verdict conditions. The first two claims were then reproduced by a test before anything was changed. `ScenariosTest` runs the scenarios against a stub HTTP server:

```
ScenariosTest > raceDoesNotHoldWhenLosersGetServerErrors() FAILED
    Expecting value to be false but was true
ScenariosTest > sweepDoesNotHoldWhenTheCoreSellsNothing() FAILED
    Expecting value to be false but was true
4 tests completed, 2 failed
```

The ticket count and the target check were confirmed by reading the code.

## Cause

The verdicts were written for the one failure the kit was built to catch, a double sale. They said nothing about a request that fails for any other reason.

## Fix

The client counts every 5xx answer and every request that gets no answer. A scenario with at least 1 such request does not count as held and prints the number. (It was reported as broken at first. Since [incident 0008](0008-outage-reported-as-a-break.md) it is `unclear`.) The sweep has to sell at least 1 seat, the losers of the race have to get 409, a ticket list that cannot be read is not a count, and only loopback hosts pass the target check.

## Regression tests

`ScenariosTest` (4 tests against a stub server) and `MainTest` (the target check).
