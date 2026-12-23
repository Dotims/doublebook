# doublebook

A concert ticket sale engine that anyone may try to break: buy a taken seat, or the same seat twice. An independent auditor checks the written invariants while the sale runs, and every successful break becomes a public report with a fix and a regression test.

Status: under construction. Stage 1 of the [plan](docs/plan.md) runs end to end on one machine: the sale core, the auditor, a command-line attack kit, and a deliberately broken core that the auditor has to catch. There is no public instance yet, and this file makes no performance claims.

## Try it yourself

You need Docker with Compose, Java 25, `make` and `openssl`.

```sh
make up       # PostgreSQL 19, the core and the auditor in containers
make attack   # 4 attack scenarios, then the auditor's verdict
make judge    # the same race against a broken core, which the auditor has to catch
```

`make attack` printed this on 2026-12-23 ([report](docs/reports/2026-12-23-attack-kit.md)):

```
race-one-seat  held    1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
replay         held    50 copies: 1 distinct holds, 1 distinct purchases, 1 tickets, reused key: 422
steal-hold     held    foreign token answered [404, 404], altered tokens [401, 401, 401, 401, 401, 401], owner bought: true, thief tickets: 0
sweep          held    200 buyers, 40 seats: 40 purchases, 40 tickets on 40 distinct seats
auditor        0 new violations after 1352 attempts (events checked: 86, last check 0.1 s ago)
```

Each line is one scenario and what the API let through. The last line is the auditor's verdict. The kit waits until the auditor has completed 2 more checks, so at least 1 of them started after the last attack request, and until it has read every event of the attack. If that takes longer than 30 seconds, or if the auditor is blind or was restarted, the kit prints `no verdict` with the reason and exits with status 3. `make down` stops the stack and deletes its data.

The kit attacks `localhost` only. It refuses any other host unless you set `DOUBLEBOOK_I_OWN_THE_TARGET=yes`. A scenario counts as broken when any of its requests gets a 5xx answer or no answer at all.

## What is promised

[docs/spec/invariants.md](docs/spec/invariants.md) is the contract. It lists 12 invariants and says, for each one, how it classically breaks, what enforces it, what audits it and which attack goes after it. The last table in that file shows what is in place today.

Right now I1 (a seat has at most 1 valid ticket), I2 (a seat has at most 1 live hold) and I3 (an event never sells more tickets than it has seats) are enforced, audited and attacked. I6 (holds end) is enforced and audited, apart from the payment extension, which does not exist yet. I7 and I8 (a repeated request has one effect, only the owner can act) are enforced and tested. Their independent audit needs a request log outside the core, which stage 2 adds. Everything about payments belongs to stage 3.

## How it works

```mermaid
flowchart LR
  kit[attack kit] -->|HTTP| core
  core -->|guarded UPDATE and event row, one statement| pg[(PostgreSQL 19)]
  auditor -->|read-only role: state queries, event feed| pg
  auditor -->|violations and frozen evidence| audit[(schema audit)]
  kit -->|verdict| auditor
```

- The core changes a seat only through a guarded `UPDATE` on the seat row and writes a domain event in the same statement. Seat rows are locked in seat order, every deadline comes from the database clock, and selling a seat never reads the clock. A request for a seat that is already taken is refused by 1 read, before anything is written.
- The auditor is a separate process with its own database role. It shares no code with the core, and the build fails if it ever depends on it. Every second it runs 7 state queries and replays new seat events through its own model of a seat. On a violation it copies the evidence and writes an incident draft.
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
| Attack kit | The same attacks from outside, over HTTP, judged by the auditor. |
| `ScenariosTest`, `VerdictTest` | The kit's own logic against a stub server: a scenario fails when the core answers with errors or sells nothing, and there is no verdict from an auditor that has not seen everything. |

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

## Incidents

No run so far has sold a seat twice in the real core. Every flaw found in the core, in the judge or in the attack kit gets a report with the cause, the fix and a regression test.

| # | What | Found by |
| --- | --- | --- |
| [0001](docs/incidents/0001-auditor-gap-timer.md) | The auditor could report a lost event too early. A false alarm that no run triggered. | unit test |
| [0002](docs/incidents/0002-attack-kit-verdict.md) | The attack kit could print `held` while the core was failing. | review, then a test |
| [0003](docs/incidents/0003-auditor-blind-behind-open-transaction.md) | The auditor could stop seeing new events and still report a clean, fresh check. | review, then a test |
| [0004](docs/incidents/0004-auditor-out-of-memory-on-restart.md) | The auditor ran out of memory when it restarted on 300,000 events. | review, then a run in its container |
| [0005](docs/incidents/0005-violations-the-auditor-could-miss.md) | The auditor could forget a violation, count 2 as 1, or miss a ticket issued to the wrong buyer. | review, then tests |
| [0006](docs/incidents/0006-altered-token-accepted.md) | The core accepted a session token with a changed last character. It gave no extra access, but invariant I8 forbids it. | review, then a test |

## Limitations

- Everything runs on one machine. There is no public instance, no load test and no performance number yet.
- Payment is a stub that succeeds at once. The payment flow and its invariants (I4, I5, I9) are stage 3.
- I7 has no independent audit until requests are logged outside the core. For I8 the auditor checks only that a ticket goes to the buyer who held the seat.
- A buyer whose hold has expired cannot start a new hold for that event until the cleanup job has marked the old one, which it does every second. Other buyers are not affected and can take the seats from the deadline on.
- One person can open many sessions and hold many seats until the holds expire. Limits per address will slow this down without preventing it.
- A sale and its tickets are deleted about a day after the sale opens, an event made for attacks after 16 to 42 minutes. If the auditor is down for longer than that, it never sees those events.
- Flyway 12.11 warns that PostgreSQL 19 is newer than the versions it was verified with. The migrations run, and the tests use the same version.

An independent review on 2026-12-23 found no way to sell a seat twice. It did find gaps in the judge and in the attack kit, which are fixed and have tests (incidents 0002 to 0006). One finding is still open:

- The auditor would not notice a seat that changed without an event. It compares the state with the invariants and replays the events, but it does not yet compare the two with each other.

## More

[Plan](docs/plan.md), [prior art](docs/prior-art.md), [security policy](SECURITY.md), [contributing](CONTRIBUTING.md).

## License

MIT, see [LICENSE](LICENSE).
