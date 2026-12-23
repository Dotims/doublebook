# 0014. Tickets are compared with the provider's own ledger

Date: 2026-12-23. Status: accepted.

## Context

I4 and I5 are about money, and the core is a poor witness for them. If it is wrong about a payment, everything it stores about that payment is wrong in the same way, and a check over its tables finds nothing. The payment provider has a record of its own ([decision 0013](0013-payments.md)). That record is in another system with another clock. The auditor cannot read both at one instant, so it will see differences that are only a matter of time.

## Decision

1. The auditor asks the provider for its ledger directly, with a key that can read and do nothing else. It stores the sums per payment in its own schema, in 1 transaction with its position in the ledger. What the core has stored about payments is never used.
2. 5 SQL checks compare these sums with the tickets and purchases, every second. What a ticket is worth comes from the seat, so a purchase with a wrong amount is noticed too.
3. The ledger is read first and the database last. A ticket can therefore be newer than what the auditor knows about its payment. A finding counts only if the same finding, with the same numbers, was there before the ledger was last read to its end and is there again after it. An honest ticket passes this test at any speed, because its money was in the ledger before the ticket was written.
4. Money without tickets gets 60 seconds (`G_settle`). They start when the auditor first sees the money, by the clock of its own database.
5. An auditor that has not read the ledger to its end for 10 seconds calls itself blind and accuses nobody. If the provider has lost entries, the auditor reads the ledger again from the beginning. Purchases from before the loss that the provider no longer knows are counted in public as unchecked.

| Check | Rule | It fails when |
| --- | --- | --- |
| `ticket-not-paid` | I4 | the tickets of a purchase are worth more than the provider kept for it |
| `without-ticket` | I5 | the provider keeps more than the tickets are worth, for longer than 60 seconds |
| `refunded-too-much` | I5 | more went back than was taken |
| `event-does-not-add-up` | I5 | the money and the tickets of a whole event differ, although none of its purchases is open and no money without tickets has come in for 60 seconds |
| `status-differs` | I9 | a purchase says PAID, FAILED or REFUNDED, and the ledger says something else |

## Rejected

- Checking the core's own `payment` table. It is cheaper and needs no second system, and it would only show that the core agrees with itself.
- Using the notices as evidence. They can be lost, and the core is the one who receives them.
- Waiting for a fixed time before any accusation. A provider or an auditor that is slower than expected would make every fixed time wrong, and a ticket without money would always be reported late. The rule in point 3 needs no clock.

## Consequences

- A ticket without money is reported after 2 checks. Money without a ticket is reported after a minute, which can be later than the verdict of the attack kit. The public status shows it then.
- `event-does-not-add-up` may wait for a long time on a busy sale. The checks for single purchases do not wait.
- The ledger is taken as the truth. A provider that is wrong about its own money would make the auditor accuse an honest core.
- An entry belongs to an event only if the event is not younger than the entry. This is the only place where the clocks of 2 machines are compared, with a tolerance of 5 seconds. If they differ by more, payments are counted as unchecked.

## Tested by

`MoneyChecksTest` breaks the books by hand in 10 ways, at least one for every check, each caught by exactly the checks that should catch it. It also covers a provider that is away, one that has lost its past, and a restart of the auditor. `MoneyJudgeTest` runs the real core against the real simulator with every card, and the auditor stays silent. With somebody between the 2 who lies to the core about captures and refunds, it finds each lie.
