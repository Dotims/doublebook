# Invariants

This file is the contract of the system. Everything else in the repository either enforces one of these statements, checks it, or attacks it. The public challenge is won by making the auditor record a violation of I1 to I11.

The "Since" line under each invariant names the plan stage that delivers its enforcement, its audit and its attacks (see [plan.md](../plan.md)). An invariant is only claimed in the README once all three exist.

## Terms

| Term | Meaning |
| --- | --- |
| Event | One concert with numbered seats. It takes new holds until its closing time. Once its last hold must have ended, it is deleted with everything that belongs to it ([decision 0009](../decisions/0009-event-lifetime.md)). |
| Seat | One place at one event. It is free, held or sold. |
| Hold | A buyer's temporary exclusive claim on 1 to 4 seats of one event. It has a deadline. |
| Purchase | The attempt to pay for one hold. A hold has at most one purchase. |
| Payment | The payment provider's record for a purchase. The provider's ledger is the truth about money. |
| Ticket | Proof that a buyer owns a seat. It is valid or void. |
| Buyer | A pseudonymous session. There are no accounts and no personal data. |
| Attempt | One request to hold, buy or give back a seat that the edge has passed on, whatever became of it. |
| Database time | The PostgreSQL server clock, read through the SQL function `db_now()`. Every deadline is computed and compared there, so application clocks never decide who gets a seat. |

## Parameters

Defaults of the demo configuration. An event can override them.

| Name | Default | Meaning |
| --- | --- | --- |
| `T_hold` | 120 s | Lifetime of a new hold. |
| `T_pay` | 180 s | One-time extension granted when checkout starts. |
| `T_max` | 300 s | Upper bound on the lifetime of any hold, counted from its creation. |
| `T_cool` | 60 s | After a hold expires, its buyer cannot hold the same seats again for this long. |
| `T_sale` | 24 h | Time from the creation of a public sale to its closing. |
| `T_arena` | 15 min | The same for an event made for attacks. |
| `N_seats` | 4 | Seats per hold. |
| `N_holds` | 1 | Live holds per buyer per event. |
| `N_arena` | 50,000 | Seats in all events made for attacks that have not been deleted yet. |
| `G_settle` | 60 s | Time the system has to turn a captured payment into tickets or a refund. |
| `G_reap` | 5 s | Time an expired hold may still show as held when nobody competes for the seat. |

## Safety invariants

### I1. No double sale

At every instant each seat has at most 1 valid ticket.

- How it classically breaks: two transactions both read "free" and both write "sold".
- Enforced by: the conversion from held to sold is a single conditional `UPDATE` that changes the seat only if it still carries this hold. A partial unique index on valid tickets per seat is the backstop if the application logic is wrong.
- Audited by: a state query for seats with more than 1 valid ticket, the seat model replaying the event stream, the wire log (2 different tickets promised for one seat), and a check that the unique index still exists.
- Attacked by: `race-one-seat`, `expired-hold-race`, `release-while-paying`, `sweep`, `random-crowd`.
- Since: stage 1.

### I2. Exclusive holds

At every instant each seat has at most 1 live hold, and a ticket is only ever issued to the hold that owns the seat at that moment.

- How it classically breaks: an expired hold is given to a second buyer while the first buyer's payment is still on its way, and both end up with the seat.
- Enforced by: claiming is a conditional `UPDATE` guarded by "free, or held with a deadline in the past". Taking over an expired hold moves the seat to the new hold in that one statement. The old hold's own row is marked expired by the cleanup job, because touching it here would break the lock order (see [decision 0004](../decisions/0004-lock-order.md)).
- Audited by: state query for seats referenced by 2 live holds, seat model (a `SeatHeld` on a seat whose current hold has not ended).
- Attacked by: `race-one-seat`, `expired-hold-race`, `multi-seat-overlap`, `late-webhook`, `random-crowd`.
- Since: stage 1.

### I3. Capacity

An event never has more valid tickets than seats, and every hold and ticket points at a seat that exists in that event.

- Enforced by: foreign keys, plus I1.
- Audited by: a count per event and an orphan query. It is checked separately from I1 because overselling by count is how the failure shows up in systems without seat numbers.
- Attacked by: `sweep`.
- Since: stage 1.

### I4. No ticket without money

Every valid ticket belongs to a purchase whose payment is captured for the full price and not refunded, according to the provider's own ledger.

- How it classically breaks: the ticket is issued when the buyer returns from the payment page, before the provider has confirmed anything, or a notification with a smaller amount is accepted.
- Enforced by: tickets are created only inside the settlement transaction. It works with what the provider has answered to the core itself, and it sells only for the full price in the right currency ([decision 0013](../decisions/0013-payments.md)).
- Audited by: the value of the valid tickets of each purchase against the provider's ledger, which the auditor fetches from the provider directly ([decision 0014](../decisions/0014-tickets-compared-with-money.md)).
- Attacked by: `forged-webhook`, `underpay`.
- Since: stage 3.

### I5. No money without a ticket

Every payment the provider captured ends in exactly one of two outcomes within `G_settle`: valid tickets for every seat of the purchase, or a full refund. It never ends in both, in neither, or in either one twice. Once nothing is in flight, captured minus refunded equals the sum of the prices of valid tickets, per event.

- How it classically breaks: the capture notification arrives after the hold expired and the seat went to someone else, and nobody refunds the first buyer.
- Enforced by: settlement decides between ticket and refund in one transaction, and a driver asks the provider about every purchase that is still open until it has an answer.
- Audited by: the provider's ledger against the tickets, with the grace period, and the money equation per event.
- Attacked by: `late-webhook`, `duplicate-webhook`, `out-of-order-webhooks`, `provider-timeout`, `underpay`, `release-while-paying`.
- Since: stage 3.

### I6. Holds end

(a) From its deadline on, a hold blocks nobody: a claim made at or after the deadline succeeds as if the seat were free.
(b) The deadline is never later than creation plus `T_max`, and it is extended at most once, when checkout starts.
(c) After a hold expires, its buyer cannot hold any of the same seats again for `T_cool`.

- How it classically breaks: every call to an endpoint refreshes the timer, so a script keeps a seat forever.
- Enforced by: the deadline is written by the database from database time, the extension is guarded by a flag in the same `UPDATE`, and claims treat a past deadline as free without waiting for a cleanup job.
- Audited by: seat model (hold lifetime, number of extensions, takeover only after the deadline, a pause before the same buyer holds the seat again), state query for deadlines beyond `T_max`.
- Attacked by: `expired-hold-race`, `rehold-loop`, `random-crowd`.
- Since: stage 1 for (a) and for the `T_max` bound in (b), stage 3 for the single extension and for (c).

### I7. Idempotency

All requests of one buyer that carry the same `Idempotency-Key` cause at most 1 effect and return the same resource. A key reused with a different request body is rejected and has no effect.

- How it classically breaks: the client times out, retries, and the server runs the purchase a second time.
- Enforced by: the idempotency record is inserted in the same transaction as the effect, under a unique key on buyer and key.
- Audited by: wire log (requests with the same session and key must get the same result, and the answer must fit the request).
- Attacked by: `replay`, `connection-abort`.
- Since: stage 1.

### I8. Ownership

An operation on a hold, purchase or ticket takes effect only if the request carries a valid token of its owner. Requests with a missing, expired, forged or altered token have no effect.

- Enforced by: signature and expiry checks before any handler runs, and the owner's id is part of the `WHERE` clause of every write.
- Audited by: wire log (a token that worked was handed out by the edge and had not expired, and the hold or ticket belongs to its buyer), seat model (a ticket goes to the buyer who held the seat).
- Attacked by: `steal-hold`.
- Since: stage 1.

### I9. Payment notifications

Notifications that are forged, duplicated, delayed or out of order never change the result. A notification without a valid signature has no effect, a repeated one has no further effect, and the final state of a purchase depends only on the set of authentic provider facts, in any order of arrival.

- Enforced by: signature and timestamp check, and a rule that a notice decides nothing. It is written into the history of the purchase and makes the core ask the provider, whose answers only add up.
- Audited by: the provider's ledger and the final state of the purchase must agree.
- Attacked by: `forged-webhook`, `duplicate-webhook`, `out-of-order-webhooks`, `late-webhook`.
- Since: stage 3.

### I10. Queue fairness

Not built. This is the rule that a waiting room would have to keep, and none of the attacks named here exists.

(a) A buyer gets one position per event, assigned in join order. Joining again returns the same position.
(b) Admission follows position: if buyer A has a smaller position than buyer B, A is admitted no later than B.
(c) While a sale is gated, no hold is created without a valid admission for that buyer and event.

- Enforced by: an atomic counter in Redis, a monotonic admission watermark, and signed admission tokens that the core verifies.
- Audited by: join and admission records from the edge, checked for monotonic order, and every hold on a gated event matched to an admission.
- Attacked by: `queue-jump`, `rejoin-flood`, `forged-admission`, `bypass-edge`.
- Since: stage 4.

### I11. Truthful answers

If the API answered that a hold was created or a ticket was issued, the database agrees: the hold or ticket exists, or has since ended through a legal transition. This stays true when the database, the broker or a service crashes right after the answer. An error or a lost answer may hide a success, and the client learns the truth by retrying with the same key. A success answer is never wrong.

- How it classically breaks: the response is sent before the transaction commits, or the commit is acknowledged before it is durable.
- Enforced by: responses are written after commit, and PostgreSQL runs with synchronous commit.
- Audited by: every success in the wire log must have its hold, ticket or release in the database, for as long as the event exists. The fault tests run without the edge and its log. There the answers that buyers got are judged against a model of a seat, and the auditor checks the state.
- Attacked by: `connection-abort`. Killing the database or the core in the middle of a request takes more than an HTTP client, so it belongs to the fault tests (`make faults`).
- Since: stage 2 live, stage 3 under faults.

## The judge itself

### I12. Audit integrity

Every committed state change writes exactly one event in the same transaction, events of one seat carry consecutive versions, and the auditor sees all of them. If the auditor finds a gap it cannot close within the grace period, it reports itself blind. It does the same when committed events stay out of its reach behind an open transaction for longer than the grace period. The same goes for the wire log: attempts that never reached it are counted in public. It never reports 0 violations over data it has not seen.

A blind auditor is reported in its own category on the evidence page. Blinding the judge is a finding and gets an incident report.

Since: stage 1 against the event table, stage 2 against the broker.

## Liveness objectives

These are measured and shown, and a miss is a degradation. A miss is not a break of the challenge.

| Id | Objective |
| --- | --- |
| L1 | An expired hold is released within `G_reap` when nobody competes for the seat. |
| L2 | A captured payment is settled within `G_settle`. |
| L3 | The auditor completes a full state check at least every 5 s and its stream lag stays under 5 s. |

## The seat model

The auditor and the history checker in the tests share one idea of a seat. It is small on purpose.

```
state  = Free
       | Held(hold, buyer, deadline)
       | Sold(ticket, buyer)

claim(buyer, t)   Free                       -> Held(h, buyer, t + T_hold)      ok
                  Held(h0, _, d) and d <= t  -> Held(h, buyer, t + T_hold)      ok, h0 expired
                  otherwise                  -> unchanged                       conflict
extend(h, t)      Held(h, b, d), first time  -> Held(h, b, min(d + T_pay, created + T_max))
release(h)        Held(h, _, _)              -> Free
sell(h)           Held(h, b, _)              -> Sold(k, b)                      ticket
                  otherwise                  -> unchanged                       refund
void(k)           Sold(k, _)                 -> Free
```

`sell` does not look at the clock. A hold that is past its deadline but that nobody has taken over can still be sold, because refusing would hurt the buyer and help no one. This is why safety does not depend on time at all: only `claim` reads the clock, and a wrong clock can end a hold early or late but cannot produce 2 owners.

## Evidence the auditor uses

| Source | What it is | What it catches |
| --- | --- | --- |
| Database state | Read-only SQL on the core's tables, through a separate database role. | Violations that persist. |
| Event stream | Domain events written in the same transaction as the change. | Violations in the order of things, even if the end state looks fine. |
| Wire log | Requests and answers recorded at the edge, outside the core. | Answers that the database does not back up. |
| Provider ledger | The payment simulator's own records, fetched from it directly. | Money that the core lost track of. |

## What is in place today

Updated with every stage. Last update: 2026-12-24, fault tests of stage 3.

| Invariant | Enforced | Audited by | Attacked by |
| --- | --- | --- | --- |
| I1 | yes | state queries, seat model, index check, wire log | `race-one-seat`, `expired-hold-race`, `release-while-paying`, `sweep`, `random-crowd` |
| I2 | yes | state queries, seat model | `race-one-seat`, `expired-hold-race`, `multi-seat-overlap`, `late-webhook`, `random-crowd` |
| I3 | yes | count per event | `sweep` |
| I4 | yes | provider's ledger | `forged-webhook`, `underpay` |
| I5 | yes. An order that reaches the provider after the core has given up, and whose notice is lost as well, is found but not repaired | provider's ledger | `late-webhook`, `duplicate-webhook`, `out-of-order-webhooks`, `provider-timeout`, `underpay`, `release-while-paying` |
| I6 (a) | yes | seat model: a takeover is legal only after the deadline | `expired-hold-race`, `random-crowd` |
| I6 (b) | yes | seat model, state query | a second checkout is covered by a test |
| I6 (c) | yes, for holds that expired | seat model | `rehold-loop` |
| I7 | yes | wire log | `replay`, `connection-abort` |
| I8 | yes | wire log, seat model. An effect that no request explains is found only if its answer was recorded | `steal-hold` |
| I9 | yes | provider's ledger | `forged-webhook`, `duplicate-webhook`, `out-of-order-webhooks`, `late-webhook` |
| I11 | yes | wire log | `connection-abort`, and the fault tests, which kill the core and the database in the middle of requests. They run without the edge and its log |
| I12 | yes, against the event table | version gaps and reuse, events held back by an open transaction, attempts missing from the wire log. A seat that changed without an event would go unnoticed | not yet |

I10 needs the waiting room, which is not built, so nothing here claims it.

## Out of scope

- Denial of service, attacks on the infrastructure or on other visitors. The rules forbid them.
- Hoarding through many sessions. Sessions are free, so one person can hold many seats under many pseudonyms until the holds expire. Limits per address make this slower. They do not prevent it, and the README says so.
- Getting around the pause of I6 (c). It applies to holds that expired. A buyer who gives a hold back shortly before the deadline, or pays with a card that is declined, can hold the same seats again at once.
