# doublebook

A concert ticket sale that anyone may try to break: buy a taken seat, or the same seat twice. An independent auditor checks the written rules while the sale runs, and every successful break becomes a public report with a fix and a regression test.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/race-dark.webp">
  <img src="docs/images/race-light.webp" alt="The result of a race: 200 buyers asked for one seat at the same moment. One of them got it. The others are split into those who stood in line for it and those who found it taken.">
</picture>

Status: under construction. Stage 2 of the [plan](docs/plan.md) runs end to end on one machine: the sale with a live seat map, an attack console in the browser, a bot that keeps attacking, the auditor, and a deliberately broken core that the auditor has to catch. There is no public instance yet, and this file makes no performance claims.

## Try it yourself

You need Docker with Compose, Java 25, Node 22.12 or newer, `make` and `openssl`.

```sh
make up       # builds everything and starts 6 containers, then open http://localhost:18080
make attack   # 4 attack scenarios from the command line, then the auditor's verdict
make judge    # the same race against a broken core, which the auditor has to catch
```

On the page you can send up to 500 buyers at one seat and see what happened to every request. You can buy a seat on the live map while the bot and a few simulated buyers use the same sale. There is also a short Python script to copy as a start for an attack of your own.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/hall-dark.webp">
  <img src="docs/images/hall-light.webp" alt="The live seat map with 5,000 seats in five sections around a stage. Sold seats are grey, and seats that somebody is deciding about are marked.">
</picture>

`make attack` printed this on 2026-12-23 ([report](docs/reports/2026-12-23-attack-kit.md)):

```
race-one-seat  held     1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
replay         held     50 copies: 1 distinct holds, 1 distinct purchases, 1 tickets, reused key: 422
steal-hold     held     foreign token answered [404, 404], altered tokens [401, 401, 401, 401, 401, 401], owner bought: true, thief tickets: 0
sweep          held     200 buyers, 40 seats: 40 purchases, 40 tickets on 40 distinct seats
auditor        0 new violations after 1352 attempts (requests read: 1420, seat events checked: 107, last check 0.2 s ago)
```

Each line is one scenario and what the API let through. The last line is the auditor's verdict. The kit waits until the auditor has completed 2 more checks, so at least 1 of them started after the last attack request, and until it has read every event and every request of the attack. If that takes longer than 30 seconds, or if the auditor is blind, was restarted or misses a request, the kit prints `no verdict` with the reason. `make down` stops the stack and deletes its data.

A scenario ends in one of 3 ways. `broken` means that at least 1 answer contradicts the rule. `held` means that every request was answered and every answer fits. Everything else is `unclear`, for example when the core gave errors or no answer. The kit exits with 1 if anything was broken, with 3 if something could not be judged, and with 0 only if everything held.

The kit runs inside the stack and goes through the edge like every visitor. A key lets it pass the limit of requests. Started by hand, it attacks `localhost` only and refuses any other host unless you set `DOUBLEBOOK_I_OWN_THE_TARGET=yes`.

## What is promised

[docs/spec/invariants.md](docs/spec/invariants.md) is the contract. It lists 12 invariants and says, for each one, how it classically breaks, what enforces it, what audits it and which attack goes after it. The last table in that file shows what is in place today.

Right now I1 (a seat has at most 1 valid ticket), I2 (a seat has at most 1 live hold) and I3 (an event never sells more tickets than it has seats) are enforced, audited and attacked. I6 (holds end) is enforced and audited, apart from the payment extension, which does not exist yet. I7 (a repeated request has one effect) and I8 (only the owner can act) are attacked as well, and they are audited from outside the core: the edge records every request with its answer, and the auditor compares what visitors were told with the database. That also covers I11 (a success answer is never wrong) in normal operation. Crashes in the middle of a request, and everything about payments, belong to stage 3.

## How it works

```mermaid
flowchart LR
  visitor[browser or script] -->|page and API| edge
  bot[attack service] -->|attacks| edge
  edge -->|plain API paths only| core
  core -->|guarded UPDATE and event row, one statement| pg[(PostgreSQL 19)]
  core -->|committed seat events| kafka[(Kafka)]
  edge -->|every write and its answer| kafka
  kafka -->|seat events| edge
  kafka -->|what visitors were told| auditor
  edge -->|live seat map| visitor
  auditor -->|read-only role: state queries, event feed| pg
  auditor -->|violations and frozen evidence| audit[(schema audit)]
```

- The core changes a seat only through a guarded `UPDATE` on the seat row and writes a domain event in the same statement. Seat rows are locked in seat order, every deadline comes from the database clock, and selling a seat never reads the clock. A request for a seat that is already taken is refused by 1 read, before anything is written.
- The edge is the only way in. It serves the page, limits requests per address, can switch the challenge off, and records every request that can change something together with its answer. It has no access to the database.
- Seat events reach the live map through an outbox. The core writes an event row with every change, and a relay publishes committed rows to Kafka. A stopped broker delays the map and never stops the sale.
- The auditor is a separate process with its own database role. It shares no code with the core, and the build fails if it ever depends on it. Every second it runs 7 state queries, replays new seat events through its own model of a seat, and compares every hold, ticket and release that a visitor was promised with the database in 9 more queries. It counts the requests whose record is missing and calls itself blind when it is behind. On a violation it copies the evidence and writes an incident draft.
- The `lab` module holds a naive check-then-act version of the sale path and ships in no image. `JudgeTest` runs the same race against both versions. The auditor has to find nothing in the real core and a double sale in the broken one.

More in [architecture](docs/architecture.md).

## How it is tested

| Test | What it shows |
| --- | --- |
| `SalePathTest` | On a real PostgreSQL 19, 64 buyers race for 1 seat and end with 1 hold and 1 ticket. Overlapping holds of several seats are all or nothing, and a hold locks its seats in ascending order. A refused request writes nothing. Replays, foreign buyers and expired holds behave as the spec says. |
| `ApiContractTest` | The public contract over HTTP: status codes, error codes, the replay header, 401 for a token that is damaged, respelled or older than its buyer. |
| `HoldReaperTest` | The cleanup job ends expired holds and frees only the seats they still own. |
| `EventPurgeTest` | A closed sale takes no new holds and finishes the old ones. An old event disappears with everything that belongs to it, and nothing else does. |
| `SeatWritersTest` | SQL that writes to the seat table lives in 5 classes: the catalog, which creates the rows, the 3 that change them, and the cleanup that deletes them. |
| `SeatModelTest`, `HistoryAuditTest` | The auditor's own model: each legal step, each kind of illegal step with the invariant it breaks, events that arrive out of order, and gaps. |
| `EventFeedTest` | The auditor's reader on a real PostgreSQL: late commits are not skipped, a backlog behind an open transaction is measured, a long history arrives in pages, a failed read is repeated. |
| `AuditorChecksTest` | Sabotage by hand on the real schema. Each of the 7 state queries is triggered at least once, and no other check may fire. A violation survives a failed check and a restart, and is counted again only when it happens again. |
| `JudgeTest` | The auditor catches the broken core, stays silent on the real one and calls itself blind while an open transaction hides new events. |
| `WireJudgeTest` | The real core sells seats, then something breaks behind its back in 10 ways: a lost commit, a second sale of a seat, a hold that changed hands, a token that nobody was given. Each is caught by exactly the checks that should catch it. A record that was lost, cut or replaced leads to a public count of what is missing and never to an accusation. |
| `EdgeLogTest`, `WireParserTest` | How the auditor counts what it has not seen, and how it reads each line of the record. |
| `OutboxRelayTest` | On a real Kafka: the stream ends in the state of the seat table, a sale goes on while the broker is stopped and nothing is lost, and a crash before the cursor moves sends events twice without any effect. |
| `ProxyTest`, `GuardTest` | What the edge lets through: plain paths, listed headers, small bodies in UTF-8, a limit per address. Every write is recorded without the visitor's token, also while the broker is frozen or restarts. |
| `WireLogTest` | The record opens before the first request, counts every second, closes with a last count, and opens again when the broker has lost it. |
| `LiveMapTest`, `SeatViewTest` | Every viewer of the map ends with the real state, whatever order the news arrives in. A slow viewer is disconnected and holds up nobody. |
| Attack kit | The same attacks from outside, over HTTP, judged by the auditor. |
| `ScenariosTest`, `BotTest`, `VerdictTest` | The kit's own logic against a stub server: an outage is neither a success nor a break, and there is no verdict from an auditor that has not seen everything. |
| `web/src/**/*.test.ts` | The geometry of the hall and the replay of a race: every seat is found where it is drawn, no seat of an open section lies under a panel, a finger gets at least 24 pixels. |
| `web/e2e` | The page in a real browser, on a computer and a phone: a race, a purchase, a purchase with the keyboard alone, a second visitor who sees a seat change, accessibility rules and contrast in both themes. |

Not done yet: property tests with random interleavings, a checker for the histories clients observe, and fault injection.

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

## Incidents

No run so far has sold a seat twice in the real core. Every flaw found in the core, in the judge, in the attack kit or in the edge gets a report with the cause, the fix and a regression test.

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

## Limitations

- Everything runs on one machine. There is no public instance, no load test and no performance number yet.
- Payment is a stub that succeeds at once. The payment flow and its invariants (I4, I5, I9) are stage 3.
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
