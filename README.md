# doublebook

A concert ticket sale that anyone may try to break: buy a taken seat, or the same seat twice. An independent auditor checks the written rules while the sale runs, and every successful break becomes a public report with a fix and a regression test.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/race-dark.webp">
  <img src="docs/images/race-light.webp" alt="The result of a race: 200 buyers asked for one seat at the same moment. One of them got it. The others are split into those who stood in line for it and those who found it taken.">
</picture>

Status: under construction ([plan](docs/plan.md)). On one machine it runs end to end: the sale with a live seat map, payments through a made-up provider that misbehaves on request, an attack console in the browser, a bot that keeps attacking, the auditor, and a deliberately broken core that the auditor has to catch. There is no public instance yet, and this file makes no performance claims.

## Try it yourself

You need Docker with Compose, Java 25, Node 22.12 or newer, `make` and `openssl`.

```sh
make up       # builds everything and starts 7 containers, then open http://localhost:18080
make attack   # 16 attacks from the command line, then the auditor's verdict
make judge    # the same race against a broken core, which the auditor has to catch
```

On the page you can send up to 500 buyers at one seat and see what happened to every request. You can buy a seat on the live map while the bot and a few simulated buyers use the same sale. There is also a short Python script to copy as a start for an attack of your own.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/hall-dark.webp">
  <img src="docs/images/hall-light.webp" alt="The live seat map with 5,000 seats in five sections around a stage. Sold seats are grey, and seats that somebody is deciding about are marked.">
</picture>

At the checkout you choose what goes wrong at the payment provider. It can take the money and let the first request hang, take only half of it, or report everything 5 times or in the wrong order. The page then shows who said what until the purchase has come to an end. Nobody is charged, because the provider is made up as well.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/payment-dark.webp">
  <img src="docs/images/payment-light.webp" alt="A purchase whose provider took the money and let the first request hang. The panel shows 2 tickets and the steps: the sale asks for 340 euros, the provider's notice says it took them, the answer to request 2 says the same, the sale writes the tickets, and request 1 got no answer.">
</picture>

`make attack` printed this on 2026-12-24 ([report](docs/reports/2026-12-24-attack-kit.md)):

```
race-one-seat          held     1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
multi-seat-overlap     held     2 holds granted of 100, 8 seats given out, 8 of them different
sweep                  held     200 buyers, 40 seats: 40 purchases, 40 tickets on 40 distinct seats
replay                 held     50 copies: 1 distinct holds, 1 distinct purchases, tickets: 1, reused key: 422
connection-abort       held     10 buyers hung up twice and asked again, tickets each: 1
steal-hold             held     foreign token answered [404, 404], altered tokens [401, 401, 401, 401, 401, 401], owner bought: true, thief tickets: 0
expired-hold-race      held     1 buyers got the seat, the first owner among them: true, the others: {409 SEATS_TAKEN=10}
rehold-loop            held     the same buyer had to wait for 1.03 s, another one got in before: true
random-crowd           held     23 holds and 5 paid purchases, 3327 answers about 8 seats fit together
release-while-paying   held     10 buyers: 3 paid, 7 gave the seat back, 0 did both
forged-webhook         held     0 of 100 notices accepted, the declined purchase is FAILED, the open one is PENDING, tickets: 0
duplicate-webhook      held     10 purchases with the card "repeats": {PAID=10}, tickets each: 1
out-of-order-webhooks  held     10 purchases with the card "reorders": {PAID=10}, tickets each: 1
late-webhook           held     the seat went to the next buyer (PAID, tickets: 1), the late payment is REFUNDED, tickets: 0
underpay               held     10 purchases with the card "underpays": {REFUNDED=10}, tickets each: 0
provider-timeout       held     30 purchases with the card "hangs", "errors", "silent": {PAID=30}, tickets each: 1
auditor: 0 new violations after 2633 attempts (requests read: 3190, seat events checked: 699, last check 0.1 s ago)
```

Each line is one scenario and what the API let through. The last line is the auditor's verdict. The kit waits until the auditor has completed 2 more checks, so at least 1 of them started after the last attack request, and until it has read every event and every request of the attack. If that takes longer than 30 seconds, or if the auditor is blind, was restarted or misses a request, the kit prints `no verdict` with the reason. Money without a ticket is the exception. A sale has 60 seconds to put that right, so the auditor may report it after the kit has finished. `make down` stops the stack and deletes its data.

A scenario ends in one of 3 ways. `broken` means that at least 1 answer contradicts the rule. `held` means that every request was answered and every answer fits. Everything else is `unclear`, for example when the core gave errors or no answer. The kit exits with 1 if anything was broken, with 3 if something could not be judged, and with 0 only if everything held.

The kit runs inside the stack and goes through the edge like every visitor. A key lets it pass the limit of requests. Started by hand, it attacks `localhost` only and refuses any other host unless you set `DOUBLEBOOK_I_OWN_THE_TARGET=yes`.

## What is promised

[docs/spec/invariants.md](docs/spec/invariants.md) is the contract. It lists 12 invariants and says, for each one, how it classically breaks, what enforces it, what audits it and which attack goes after it. The last table in that file shows what is in place today.

I1 to I9 and I11 are enforced, audited and attacked today:

- A seat has at most 1 valid ticket (I1) and at most 1 live hold (I2), and an event never sells more tickets than it has seats (I3).
- Nobody gets a ticket without paying the full price (I4). Nobody pays without getting the tickets or the money back (I5). Payment notices that are forged, late, repeated or out of order change nothing (I9).
- A hold ends and cannot be renewed for ever (I6), a repeated request has one effect (I7), and only the owner can act (I8).
- What the API promised to a visitor is in the database (I11).

I10 is about the waiting room, which does not exist yet, and I12 is about the auditor itself.

## How it works

```mermaid
flowchart LR
  visitor[browser or script] -->|page and API| edge
  bot[attack service] -->|attacks| edge
  edge -->|plain API paths only| core
  core -->|guarded UPDATE and event row, one statement| pg[(PostgreSQL 19)]
  core -->|orders, questions, refunds| provider[payment provider, made up]
  provider -->|signed notices| edge
  core -->|committed seat events| kafka[(Kafka)]
  edge -->|every write and its answer| kafka
  kafka -->|seat events| edge
  kafka -->|what visitors were told| auditor
  edge -->|live seat map| visitor
  provider -->|its own ledger| auditor
  auditor -->|read-only role: state queries, event feed| pg
  auditor -->|violations and frozen evidence| audit[(schema audit)]
```

- The core changes a seat only through a guarded `UPDATE` on the seat row and writes a domain event in the same statement. Seat rows are locked in seat order, every deadline comes from the database clock, and selling a seat never reads the clock. A request for a seat that is already taken is refused by 1 read, before anything is written.
- A purchase is written down before the money is asked for, and a driver then asks the provider until it knows what happened. What the provider answers is a fact. What it reports by itself is only a reason to ask again. One transaction turns the full price into tickets or sends the money back, and no transaction is open while the core waits for the provider.
- The edge is the only way in. It serves the page, limits requests per address, can switch the challenge off, and records every request that can change something together with its answer. It has no access to the database.
- Seat events reach the live map through an outbox. The core writes an event row with every change, and a relay publishes committed rows to Kafka. A stopped broker delays the map and never stops the sale.
- The auditor is a separate process with its own database role. It shares no code with the core, and the build fails if it ever depends on it. Every second it runs 8 queries over the state and replays new seat events through its own model of a seat. 10 more queries compare every hold, ticket and release that a visitor was promised with the database, and 5 compare the tickets with the provider's own ledger. It counts the requests whose record is missing and calls itself blind when it is behind. On a violation it copies the evidence and writes an incident draft.
- The `lab` module holds a naive check-then-act version of the sale path and ships in no image. `JudgeTest` runs the same race against both versions. The auditor has to find nothing in the real core and a double sale in the broken one.

More in [architecture](docs/architecture.md).

## How it is tested

| Test | What it shows |
| --- | --- |
| `SalePathTest` | On a real PostgreSQL 19, 64 buyers race for 1 seat and end with 1 hold and 1 ticket. Overlapping holds of several seats are all or nothing, and a hold locks its seats in ascending order. A refused request writes nothing. Replays, foreign buyers and expired holds behave as the spec says. |
| `PaymentTest` | The real core against the real simulator. Whatever the provider does, money and tickets agree at the end. That includes money that comes after the hold, a crash between the provider and the database, 20 workers on one payment, and the same facts in every order. |
| `NoticeTest` | A notice without the provider's signature has no effect, and a signed one only makes the core ask. |
| `PaymentSimTest` | The provider itself: one key moves money once, its ledger survives a restart, and it misbehaves in exactly the way that was ordered. |
| `ApiContractTest`, `TimeLimitsTest` | The public contract over HTTP: status codes, error codes, the replay header, 401 for a token that is damaged, respelled or older than its buyer. A request that the database does not answer in time gets a 503 and succeeds when it is repeated with the same key. A seat behind an abandoned transaction is free again in time. |
| `HoldReaperTest` | The cleanup job ends expired holds and frees only the seats they still own. |
| `EventPurgeTest` | A closed sale takes no new holds and finishes the old ones. An old event disappears with everything that belongs to it, and nothing else does. |
| `InterleavingTest`, `TurnsTest` | Up to 4 requests overlap on a real PostgreSQL, and a random generator picks whose statement runs next. The answers and the tables have to be what the same requests give one after the other, and a model without SQL says what that is. A failure prints the shortest history that still fails, with a seed that repeats it. |
| `SeatWritersTest` | SQL that writes to the seat table lives in 6 classes: the catalog, which creates the rows, the 4 that change them, and the cleanup that deletes them. |
| `SeatModelTest`, `HistoryAuditTest` | The auditor's own model: each legal step, each kind of illegal step with the invariant it breaks, events that arrive out of order, and gaps. |
| `EventFeedTest` | The auditor's reader on a real PostgreSQL: late commits are not skipped, a backlog behind an open transaction is measured, a long history arrives in pages, a failed read is repeated. |
| `AuditorChecksTest` | Sabotage by hand on the real schema. Each of the 8 state queries is triggered at least once, and no other check may fire. A violation survives a failed check and a restart, and is counted again only when it happens again. A clock that was set back does not turn a legal takeover into a violation. |
| `JudgeTest` | The auditor catches the broken core, stays silent on the real one and calls itself blind while an open transaction hides new events. |
| `WireJudgeTest` | The real core sells seats, then something breaks behind its back in 10 ways: a lost commit, a second sale of a seat, a hold that changed hands, a token that nobody was given. Each is caught by exactly the checks that should catch it. A record that was lost, cut or replaced leads to a public count of what is missing and never to an accusation. |
| `MoneyChecksTest`, `MoneyJudgeTest` | The books are broken by hand in 10 ways, and each is caught by exactly the checks that should catch it. With the real core and the real simulator the auditor stays silent for every card, and it finds the lies of somebody who sits between the 2. |
| `EdgeLogTest`, `WireParserTest` | How the auditor counts what it has not seen, and how it reads each line of the record. |
| `OutboxRelayTest` | On a real Kafka: the stream ends in the state of the seat table, a sale goes on while the broker is stopped and nothing is lost, and a crash before the cursor moves sends events twice without any effect. |
| `ProxyTest`, `GuardTest` | What the edge lets through: plain paths, listed headers, small bodies in UTF-8, a limit per address. Every write is recorded without the visitor's token, also while the broker is frozen or restarts. |
| `WireLogTest` | The record opens before the first request, counts every second, closes with a last count, and opens again when the broker has lost it. |
| `LiveMapTest`, `SeatViewTest` | Every viewer of the map ends with the real state, whatever order the news arrives in. A slow viewer is disconnected and holds up nobody. |
| Attack kit | The same attacks from outside, over HTTP, judged by the auditor. |
| `KitTest` | All 16 attacks against a real core, which has to hold. The race and the random crowd against the broken one, and both have to call it broken. |
| `SeatHistoryTest` | The checker of what buyers were told: 13 histories of one seat that it has to accept or reject. |
| `FaultTest` | One thing breaks for 2.5 seconds while 16 buyers fight over 12 seats: the core, the database or the broker is killed, the connections to the database are cut, silent, lost or slow, the provider is unreachable or silent, or the clock of the database jumps. Afterwards every buyer has an answer, all answers fit together, no purchase is left open and the auditor finds nothing. |
| `SeatScenariosTest`, `PaymentScenariosTest`, `BotTest`, `VerdictTest` | The kit's own logic against a stub server: an outage is neither a success nor a break, and there is no verdict from an auditor that has not seen everything. |
| `web/src/**/*.test.ts` | The geometry of the hall and the replay of a race: every seat is found where it is drawn, no seat of an open section lies under a panel, a finger gets at least 24 pixels. |
| `web/e2e` | The page in a real browser, on a computer and a phone: a race, a purchase, a purchase with the keyboard alone, a request to the provider that hangs, a reload in the middle of a payment, a second visitor who sees a seat change, accessibility rules and contrast in both themes. |

The fault tests take about 6 minutes, so `make test` leaves them out and `make faults` runs them. [Decision 0015](docs/decisions/0015-random-orders-histories-and-faults.md) says what the random orders, the histories and the faults do not reach.

## Decisions

| # | Decision |
| --- | --- |
| [0001](docs/decisions/0001-stack-and-versions.md) | Stack and versions |
| [0002](docs/decisions/0002-service-boundaries.md) | Service boundaries |
| [0003](docs/decisions/0003-database-clock-and-clock-free-safety.md) | One clock, and safety that does not need it |
| [0004](docs/decisions/0004-lock-order.md) | Lock order on the sale path |
| [0005](docs/decisions/0005-session-tokens.md) | Session tokens without a security framework |
| [0006](docs/decisions/0006-idempotency.md) | Idempotency keys stored with the effect |
| [0007](docs/decisions/0007-auditor-event-feed.md) | How the auditor reads events without losing any |
| [0008](docs/decisions/0008-claim-strategy.md) | How a hold claims its seats, chosen after [comparing 9 ways](docs/reports/2026-12-23-claim-strategies.md) |
| [0009](docs/decisions/0009-event-lifetime.md) | When a sale closes and when its data is deleted |
| [0010](docs/decisions/0010-outbox-and-broker.md) | How seat events leave the core |
| [0011](docs/decisions/0011-edge.md) | One public service, and a record kept outside the core |
| [0012](docs/decisions/0012-answers-compared-with-the-database.md) | What visitors were told is compared with the database |
| [0013](docs/decisions/0013-payments.md) | Taking money through a provider that may fail at any step |
| [0014](docs/decisions/0014-tickets-compared-with-money.md) | Tickets are compared with the provider's own ledger |
| [0015](docs/decisions/0015-random-orders-histories-and-faults.md) | Random orders, histories of buyers and faults as tests |
| [0016](docs/decisions/0016-time-limits.md) | Every wait for the database ends by itself |

## Incidents

No run so far has sold a seat twice in the real core. Every flaw found in merged code, in the core as well as in the judge, the attack kit, the edge or the page, gets a report with the cause, the fix and a regression test.

| # | What | Found by |
| --- | --- | --- |
| [0001](docs/incidents/0001-auditor-gap-timer.md) | The auditor could report a lost event too early. A false alarm that no run triggered. | unit test |
| [0002](docs/incidents/0002-attack-kit-verdict.md) | The attack kit could print `held` while the core was failing. | review, then a test |
| [0003](docs/incidents/0003-auditor-blind-behind-open-transaction.md) | The auditor could stop seeing new events and still report a clean, fresh check. | review, then a test |
| [0004](docs/incidents/0004-auditor-out-of-memory-on-restart.md) | The auditor ran out of memory when it restarted on 300,000 events. | review, then a run in its container |
| [0005](docs/incidents/0005-violations-the-auditor-could-miss.md) | The auditor could forget a violation, count 2 as 1, or miss a ticket issued to the wrong buyer. | review, then tests |
| [0006](docs/incidents/0006-altered-token-accepted.md) | The core accepted a session token with a changed last character. It gave no extra access, but invariant I8 forbids it. | review, then a test |
| [0007](docs/incidents/0007-spelling-bypassed-the-limit.md) | Another spelling of an address got past the limit of requests per address. | tests of the edge |
| [0008](docs/incidents/0008-outage-reported-as-a-break.md) | The bot counted a restart of the edge as a successful attack. | the counter on the page |
| [0009](docs/incidents/0009-request-with-two-readings.md) | Some requests could be read in 2 ways, so a visitor could have made the auditor accuse the core falsely. | tests, before the merge |
| [0010](docs/incidents/0010-broker-restart-erased-the-record.md) | A restart of the broker erased the record of 555 requests. | a drill on the running stack |
| [0011](docs/incidents/0011-sold-once-without-looking.md) | The page called a seat "sold once" without looking whether anybody had bought it. | a drill on the running stack |
| [0012](docs/incidents/0012-sale-stopped-after-lost-connections.md) | When the network dropped the connections to the database without closing them, the sale stopped until a restart. Nothing was sold twice, because nothing was sold at all. | fault test |
| [0013](docs/incidents/0013-clock-set-back-false-alarm.md) | After the clock of the database had been set back, the auditor reported legal takeovers of expired holds as violations. A false alarm that only a test has seen. | fault test |

## Limitations

- Everything runs on one machine. There is no public instance, no load test and no performance number yet.
- The payment provider is a simulator that was written together with the sale. It misbehaves in the ways somebody thought of.
- While the provider is down nobody can buy, and seats that have been checked out stay blocked until their hold ends, at most 5 minutes after it began.
- An order can reach the provider after the sale has given up on it. The provider's notice repairs that. If the notice is lost as well, the auditor reports the money, and nobody sends it back by itself.
- While the database is away, the core answers 503 and asks for a repeat with the same key. The page repeats by itself up to 7 times and then says that the sale did not answer. A purchase that had begun goes on when the database is back.
- If the network loses the connections to the database without closing them, the sessions that were idle stay on the server until TCP gives up on them. They hold no locks, but they count against the server's limit of connections.
- The fault tests run without the edge, so the checks of what visitors were told have not been tried under faults.
- The auditor starts from the answers that visitors got. If something changed in the database and no recorded request explains it, the auditor does not notice that as long as the result breaks no other rule. It also does not judge refusals.
- A buyer whose hold has expired cannot start a new hold for that event until the cleanup job has marked the old one, which it does every second. Other buyers are not affected and can take the seats from the deadline on.
- One person can open many sessions and hold many seats until the holds expire. The limit per address slows this down without preventing it.
- The live map can be a moment behind the sale. A seat that looks free may be gone, and the buyer then gets a refusal.
- A sale and its tickets are deleted about a day after the sale opens, an event made for attacks after 16 to 42 minutes. If the auditor is down for longer than that, it never sees those events.
- Flyway 12.11 warns that PostgreSQL 19 is newer than the versions it was verified with. The migrations run, and the tests use the same version.

An independent review on 2026-12-23 found no way to sell a seat twice. It did find gaps in the judge and in the attack kit, which are fixed and have tests (incidents 0002 to 0006). One finding is still open:

- The auditor would not notice a seat that changed without an event. It compares the state with the invariants and replays the events, but it does not yet compare the two with each other.

## More

[Plan](docs/plan.md), [prior art](docs/prior-art.md), [security policy](SECURITY.md), [contributing](CONTRIBUTING.md).

## License

MIT, see [LICENSE](LICENSE).
