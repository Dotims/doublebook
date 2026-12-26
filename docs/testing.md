# How it is tested

| Command | What it runs |
| --- | --- |
| `make test` | All Java tests except the fault tests. They start PostgreSQL and Kafka in containers. |
| `make judge` | The tests of the `lab` module: the auditor and the attack kit against the real core and against one that is broken on purpose. |
| `make faults` | `FaultTest`, about 6 minutes. `make test` leaves it out. |
| `make ci` | What the pipeline runs before it starts the stack: the formatter, all Java tests except the fault tests, and the linter, the type check, the unit tests and the build of the page. |
| `make e2e` | `web/e2e` in a real browser. The stack has to be up (`make up`). |
| `make attack` | The attack kit against the running stack. |

Every push to `main` and every pull request goes through [4 jobs](../.github/workflows/ci.yml) on GitHub: the page, the services, the auditor against a sale that is broken on purpose, and the whole stack, first under `make attack` and then in a browser. The last job fails if a rule was broken. It also fails if the auditor could not give a verdict. The [fault tests](../.github/workflows/faults.yml) run once a week.

[Decision 0015](decisions/0015-random-orders-histories-and-faults.md) says what the random orders, the histories and the faults do not reach.

## What every test shows

| Test | What it shows |
| --- | --- |
| `SalePathTest` | On a real PostgreSQL 19, 64 buyers race for 1 seat and end with 1 hold and 1 ticket. Overlapping holds of several seats are all or nothing, and a hold locks its seats in ascending order. A refused request writes nothing. Replays, foreign buyers and expired holds behave as the spec says. |
| `PaymentTest` | The real core against the real simulator. Whatever the provider does, money and tickets agree at the end. That includes money that comes after the hold, a crash between the provider and the database, 20 workers on one payment, and the same facts in every order. |
| `NoticeTest` | A notice without the provider's signature has no effect, and a signed one only makes the core ask. |
| `PaymentSimTest` | The provider itself: one key moves money once, its ledger survives a restart, and it misbehaves in exactly the way that was ordered. |
| `ApiContractTest`, `TimeLimitsTest` | The public contract over HTTP: status codes, error codes, the replay header, 401 for a token that is damaged, respelled or older than its buyer. A request that the database does not answer in time gets a 503 and succeeds when it is repeated with the same key. A seat behind an abandoned transaction is free again in time. |
| `ContractTest`, `DescriptionTest` | Every answer that the tests of the core, the edge, the attack service and the auditor get is compared with [the description of the API](openapi.yaml), and so is the list of addresses. A wrong status, type, field or error code fails the test. |
| `HoldReaperTest` | The cleanup job ends expired holds and frees only the seats they still own. |
| `EventPurgeTest` | A closed sale takes no new holds and finishes the old ones. An old event disappears with everything that belongs to it, and nothing else does. |
| `InterleavingTest`, `TurnsTest` | Up to 4 requests overlap on a real PostgreSQL, and a random generator picks whose statement runs next. The answers and the tables have to be what the same requests give one after the other, and a model without SQL says what that is. A failure prints the shortest history that still fails, with a seed that repeats it. |
| `SeatWritersTest` | SQL that writes to the seat table lives in 6 classes: the catalog, which creates the rows, the 4 that change them, and the cleanup that deletes them. |
| `SeatModelTest`, `HistoryAuditTest` | The auditor's own model: each legal step, each kind of illegal step with the invariant it breaks, events that arrive out of order, and gaps. |
| `EventFeedTest` | The auditor's reader on a real PostgreSQL: late commits are not skipped, a backlog behind an open transaction is measured, a long history arrives in pages, a failed read is repeated. |
| `AuditorChecksTest` | Sabotage by hand on the real schema. Each of the 8 state queries is triggered at least once, and no other check may fire. A violation survives a failed check and a restart, and is counted again only when it happens again. A clock that was set back does not turn a legal takeover into a violation. |
| `JudgeTest` | The auditor catches the broken core, stays silent on the real one and calls itself blind while an open transaction hides new events. |
| `WireJudgeTest` | The real core sells seats, then something breaks behind its back in 11 ways: a lost commit, a second sale of a seat, a hold that changed hands, a token that nobody was given. Each is caught by exactly the checks that should catch it. A record that was lost, cut or replaced leads to a public count of what is missing and never to an accusation. |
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
| `web/e2e` | The page in a real browser, on a computer and a phone: a race, a purchase, a purchase with the keyboard alone, a request to the provider that hangs, a reload in the middle of a payment, a second visitor who sees a seat change, the light switch, accessibility rules and contrast in both themes. |

## How the attack kit judges

`make attack` runs 16 attacks from outside. [The report](reports/2026-12-24-attack-kit.md) shows a whole run and says which rule each attack goes for.

Each line is one scenario and what the API let through. The last line is the auditor's verdict. The kit waits until the auditor has completed 2 more checks, so at least 1 of them started after the last attack request, and until it has read every event and every request of the attack. If that takes longer than 30 seconds, or if the auditor is blind, was restarted or misses a request, the kit prints `no verdict` with the reason. Money without a ticket is the exception. A sale has 60 seconds to put that right, so the auditor may report it after the kit has finished. `make down` stops the stack and deletes its data.

A scenario ends in one of 3 ways. `broken` means that at least 1 answer contradicts the rule. `held` means that every request was answered and every answer fits. Everything else is `unclear`, for example when the core gave errors or no answer. The kit exits with 1 if anything was broken, with 3 if something could not be judged, and with 0 only if everything held.

The kit runs inside the stack and goes through the edge like every visitor. A key lets it pass the limit of requests. Started by hand, it attacks `localhost` only and refuses any other host unless you set `DOUBLEBOOK_I_OWN_THE_TARGET=yes`.
