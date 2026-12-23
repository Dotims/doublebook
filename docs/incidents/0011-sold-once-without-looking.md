# 0011: the page said "sold once" without looking

- Date: 2026-12-23
- Where: `web`, `RacePage`, and `attacker`, `Race`
- Effect: Under every race with a clean verdict the page wrote "Sold once." If the winner had failed to pay, nobody would have bought the seat, and the page would still have called it sold. No race is known to have ended like that. The payment stub of that time never failed, so it took an outage right after the race.

## What happened

In a drill the core was killed while the bot was attacking. A report of the bot then said "-5 tickets". The kit uses -1 for a number that it could not read, and it had added up 5 of them. That code was new and not merged yet. A look at every other place that counts tickets found 2 more faults, and those were merged:

- The race asked each winner for their tickets and counted the entries of the answer, without checking that it was a list. An error has 5 fields and would have counted as 5 tickets. The number was part of the public stream of a race, but the page did not use it.
- The page did not look at the seat at all. It took "the auditor found nothing" for "the seat was sold once".

## Cause

The auditor looks for broken rules, and a seat that nobody bought breaks none. The verdict and the result of a race are 2 different things.

## Fix

- The race reports how many tickets its buyers can show, or nothing if the sale does not say.
- The page writes "Sold once." for 1 ticket and "Not sold." for none. If the number is unknown, it says "Not sold twice.", which is all that the auditor has checked.
- The kit keeps numbers that it could not read apart from the others and prints them as `unknown`.

## Regression tests

- `race.spec.ts`, "a seat that nobody bought is not called sold": the page gets a recorded race in which no payment went through.
- `ServiceTest.ticketsThatCannotBeReadAreNotCounted`: the sale answers the question about tickets with an error.

Both failed on the code of that time.
