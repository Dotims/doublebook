# 0008: the bot reported an outage as a break

- Date: 2026-12-23
- Where: `attacker`, `Scenarios` and `Bot`
- Effect: the public counter showed 1 broken attack although no rule had been broken. The counter is the claim this project makes, so a wrong 1 is as bad as a wrong 0.

## What happened

The edge was restarted for an update while the bot was running. One attack fell into those seconds:

```
BROKEN race-one-seat: 0 holds granted of 50, 0 purchases of 0, losers: {0 IO_ERROR=50}, failed requests: 102
```

All 102 requests failed to connect. Nobody got a seat, and nobody got it twice either.

## Cause

A scenario had 2 results, held or broken. [Incident 0002](0002-attack-kit-verdict.md) had made sure that a failing core never counts as held, so everything that was unclear became broken. That is acceptable for a person at a command line who reads the numbers. It is wrong for a counter that runs around the clock and is read by strangers.

## How it was found

By looking at the counters after 20 minutes of running. The failing test points the bot at a port where nobody listens:

```
[FAILED] BotTest outageIsNotABreak()
```

## Fix

A scenario now has 3 results.

- `broken`: at least 1 answer contradicts the rule, for example 2 winners or a stranger's token that was accepted. One such answer is enough, even if all other requests failed.
- `held`: every request was answered and every answer fits the rule.
- `unclear`: anything else. It is counted and shown separately and never as an attack that was survived.

The command line exits with 1 for `broken` and with 3 for `unclear` or for a missing verdict of the auditor. Attacks sent while the challenge is paused are `unclear` as well.

The same change fixed the loop of the bot, which swallowed an interruption and could not be stopped, and the number of attempts, which counted requests of earlier attacks again.

## Regression tests

`BotTest.outageIsNotABreak`, 2 new cases in `ScenariosTest` (a second winner among failed requests, an accepted foreign token) and `MainTest` for the exit codes.
