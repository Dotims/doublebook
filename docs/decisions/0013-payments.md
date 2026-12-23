# 0013. Taking money through a provider that may fail at any step

Date: 2026-12-23. Status: accepted.

## Context

Another company moves the money. The sale and the provider cannot commit together, so anything between them can be lost: the request, the answer, a notice, or the process that waits for one of them. Two rules have to hold anyway. Nobody gets a ticket without paying the full price (I4), and nobody pays without getting the tickets or the money back (I5).

Real providers say the same about themselves. Stripe, for example, [does not promise the order of its notices and may send one more than once](https://docs.stripe.com/webhooks), and it asks its customers to [treat the result of a request that ended in a 500 as unknown](https://docs.stripe.com/error-low-level).

## Decision

1. **The purchase comes before the money.** `POST /holds/{id}/checkout` writes the purchase with its price as PENDING, extends the hold once, and commits. From then on the purchase has to end as PAID, FAILED or REFUNDED.
2. **A driver brings every purchase to its end.** It takes a payment that is due and gives it a lease of 15 seconds in the same statement, commits, calls the provider, and writes the result in a second transaction. No transaction is open during a call. If the process dies, the lease ends and somebody else tries. A call can be repeated without moving more money: the key of a payment is the purchase, and the key of a refund is the purchase together with the amount that went back before. The buyer's own request makes the first try, so a provider that answers at once needs no second request.
3. **Answers are facts, notices are hints.** The provider also reports by itself, through a webhook. A notice with a valid signature is written into the history of the purchase and makes the driver ask the provider now. Nothing in it decides anything. A notice may therefore be lost, late, repeated or out of order, and even with a stolen secret a forged one would only cause a question.
4. **Facts only add up.** The amounts that were captured and refunded are stored as the largest values seen so far. An old answer that arrives late cannot take anything back.
5. **One transaction decides.** Settlement locks the purchase and the hold, and then the seats in order. If the full price was captured in the right currency and every seat still belongs to the hold, the seats are sold. Otherwise the seats that are left go back on sale, and what was taken goes back to the buyer. Settlement does not read the clock, so money that comes after the deadline still buys the seats if nobody has taken them over.
6. **The provider decides the race at the deadline.** When the hold has ended and the payment is still open, the driver asks the provider to cancel it. The answer says whether the money was faster.
7. **Giving up takes a minute.** If the provider does not know a payment, a lost request may still be on its way. The driver asks again until 1 minute after the end of the hold.
8. **The provider keeps its own books.** The simulator is a separate service with an append-only ledger file. The auditor reads it with a key of its own and compares every purchase and ticket with it, so the core's records about money are judged by somebody else's.
9. **Notices come in through the front door.** They take the same public way as everybody's requests, with the same limit and the same kill switch, so a forged notice and a real one meet the same checks. The simulator tries up to 5 times to deliver a notice. After that the driver finds out by itself.
10. **The history is public to the buyer.** `GET /purchases/{id}` shows what the sale asked, what the provider answered, and what it reported. The edge records the answers, because this is where a buyer is told about tickets that take longer than the checkout.

The provider misbehaves on request. The card decides how:

| Card | What the provider does | How the purchase ends |
| --- | --- | --- |
| `ok` | takes the money and answers | PAID |
| `declined` | refuses the card | FAILED |
| `slow` | takes the money after 2 seconds | PAID |
| `hangs` | takes the money and never answers the first request | PAID |
| `errors` | takes the money and answers the first request with a 500 | PAID |
| `silent` | takes the money after 2 seconds and sends no notice | PAID |
| `repeats` | sends every notice 5 times at once | PAID |
| `reorders` | sends old notices last, one of them says that the payment failed | PAID |
| `underpays` | takes half of the price | REFUNDED |
| `late` | takes the money after the hold has ended and cannot be stopped | PAID if the seats are still there, otherwise REFUNDED |

## Rejected

- Calling the provider inside the transaction. A slow provider would hold row locks and connections. A crash after the call would roll back the only trace of money that had moved.
- Believing the notice. Correctness would then depend on the delivery and the order of messages, and on 1 secret.
- Authorizing the payment first and capturing it once the seats are sold. This would turn most refunds into a dropped authorization, and it is worth adding if refunds cost money. It does not remove the problem. A capture can fail or lose its answer after the tickets were written, so the same driver would be needed for captures. [Only some payment methods support it](https://docs.stripe.com/payments/place-a-hold-on-a-payment-method).
- Commands to the provider through Kafka. What has to survive is 1 row per payment, and it changes together with the purchase and the seats. A time for the next try in that row does the job inside the same database. A topic would be a second place that has to agree with the first.
- A workflow engine. It would take over the leases and the tries, which are 1 class and 1 table here, and it would bring a server that has to be run and understood.

## Consequences

- A purchase can outlive the request that started it. The answer then says PENDING, and the client asks again until the purchase has ended.
- While the provider is down, nobody can buy. Seats that have been checked out stay blocked until the hold ends, which is at most 5 minutes after it began. Money that turns up later buys the seats or goes back.
- An order can reach the provider after the driver has given up. Its notice wakes the driver again, and the money goes back. If the notice is lost too, nobody returns the money by itself. The auditor reports such a payment after 60 seconds.
- The auditor adds up the money of a whole event only while none of its purchases is open. The checks for single purchases do not have to wait for that.
- A buyer can get around the pause of I6 (c) by giving a hold back shortly before it ends, or with a card that is declined. Sessions are free, so any limit per buyer is weak.
- The ledger of the simulator grows without end. It has to be cut before the simulator runs for weeks, which belongs to the daily cleanup of the public instance.
