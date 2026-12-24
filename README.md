# doublebook

A concert ticket sale in Java that anyone may try to break: get a seat that is already taken, or sell the same seat twice.

[![CI](https://github.com/Dotims/doublebook/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Dotims/doublebook/actions/workflows/ci.yml)
[![Java 25](https://img.shields.io/badge/Java-25-5b6478)](docs/decisions/0001-stack-and-versions.md)
[![PostgreSQL 19](https://img.shields.io/badge/PostgreSQL-19-5b6478)](docs/decisions/0001-stack-and-versions.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-5b6478)](LICENSE)

<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/race-dark.webp">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/race-light.webp">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/race-dark.gif">
  <img src="docs/images/race-light.gif" alt="A visitor presses the button that sends 200 buyers. 200 thin lines grow across a time scale, one for each request. One of them is red, because that buyer got the seat. Below, the page counts who got the seat, who stood in line and who found it taken, and says: Sold once.">
</picture>

200 buyers ask for one seat in the same moment. One gets it, the others are told why not, and a separate program confirms that it was sold once.

It is hard because a purchase can go wrong between any two steps. Two people pay for the same free seat at once, the payment provider takes the money and never answers, or the connection breaks after the database has said yes and before the buyer hears about it. The auditor, a second program with its own copy of the rules, checks every second whether the sale got all of this right.

## What has been checked

| Rule | How it was attacked |
| --- | --- |
| A seat has one owner | 200 buyers ask for one seat at once. A random scheduler overlaps up to 4 requests and picks after every SQL statement whose turn is next.<br>[InterleavingTest](core/src/test/java/dev/doublebook/core/payment/InterleavingTest.java), attack [race-one-seat](docs/reports/2026-12-24-attack-kit.md) |
| Money and tickets agree | The provider takes the money and goes silent, takes half of it, or reports it 5 times, late or in the wrong order.<br>[PaymentTest](core/src/test/java/dev/doublebook/core/payment/PaymentTest.java), [MoneyJudgeTest](lab/src/test/java/dev/doublebook/lab/MoneyJudgeTest.java), [7 of the attacks](docs/reports/2026-12-24-attack-kit.md) |
| A repeated request counts once | One request is sent 50 times. Buyers hang up before the answer and ask again.<br>Attacks [replay and connection-abort](docs/reports/2026-12-24-attack-kit.md) |
| Only the owner can use a hold | A stranger's token and 6 altered ones.<br>Attack [steal-hold](docs/reports/2026-12-24-attack-kit.md), [incident 0006](docs/incidents/0006-altered-token-accepted.md) |
| A hold ends on time | One buyer pays in the last moment while others wait for the seat. Another one keeps asking for the same seat.<br>Attacks [expired-hold-race and rehold-loop](docs/reports/2026-12-24-attack-kit.md) |
| Buyers are told the truth | Every hold, ticket and release that somebody was promised is compared with the database.<br>[WireJudgeTest](lab/src/test/java/dev/doublebook/lab/WireJudgeTest.java), attack [random-crowd](docs/reports/2026-12-24-attack-kit.md) |
| The sale recovers by itself | 11 faults while 16 buyers fight over 12 seats, such as a killed database, a silent network or a clock that jumps.<br>[FaultTest](lab/src/test/java/dev/doublebook/attacker/FaultTest.java), [incident 0012](docs/incidents/0012-sale-stopped-after-lost-connections.md) |
| The auditor notices a break | A core that is broken on purpose, 11 kinds of damage to a good one, and 10 more in its books.<br>[JudgeTest](lab/src/test/java/dev/doublebook/lab/JudgeTest.java), [WireJudgeTest](lab/src/test/java/dev/doublebook/lab/WireJudgeTest.java), [MoneyChecksTest](lab/src/test/java/dev/doublebook/lab/MoneyChecksTest.java) |

Last run on 2026-12-24 on a laptop (Intel Core i7-8850H, 31 GB RAM) with Java 25, Spring Boot 4.2.1 and PostgreSQL 19.0: 16 attacks, 11 faults, no broken rule. See [the report of the attacks](docs/reports/2026-12-24-attack-kit.md), [what every test shows](docs/testing.md) and [the 12 rules](docs/spec/invariants.md).

## Try it yourself

You need Docker with Compose, Java 25, Node 22.12 or newer, `make` and `openssl`.

```sh
make up       # builds everything and starts 7 containers, then open http://localhost:18080
make attack   # 16 attacks from the command line, then the auditor's verdict
make judge    # the same race against a broken core, which the auditor has to catch
```

`make down` stops the stack and deletes its data. On the page you can send up to 500 buyers at one seat, buy a seat yourself, and copy a short Python script as a start for an attack of your own. [The description of the API](docs/openapi.yaml) lists every request and every error code, and the tests compare it with real answers.

Part of what `make attack` prints:

```
race-one-seat          held     1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
...
replay                 held     50 copies: 1 distinct holds, 1 distinct purchases, tickets: 1, reused key: 422
...
duplicate-webhook      held     10 purchases with the card "repeats": {PAID=10}, tickets each: 1
...
underpay               held     10 purchases with the card "underpays": {REFUNDED=10}, tickets each: 0
...
auditor: 0 new violations after 2633 attempts (requests read: 3190, seat events checked: 699, last check 0.1 s ago)
```

<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/hall-dark.webp">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/hall-light.webp">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/hall-dark.gif">
  <img src="docs/images/hall-light.gif" alt="A seat map with 5,000 seats in five sections around a stage. Seats change colour as buyers hold them, give them back or buy them, and the counters above the map follow.">
</picture>

The live map of the hall at real speed, while about 11 simulated buyers a second come and go. Orange seats are held, grey ones are sold.

## The auditor

The auditor runs in a process of its own and can only read the tables of the sale. It shares no code with the core, and the build fails if it ever depends on it. Every second it runs 23 checks: 8 look for broken rules in the database, 10 compare what buyers were told with the database, and 5 compare the tickets with the books of the payment provider. It also replays the history of every seat through its own model. When a rule is broken, it keeps a copy of the evidence and writes a draft of the incident report.

`make judge` tests the auditor itself. It runs the same race against a core that first looks whether a seat is free and then takes it. The auditor has to report the double sale there, and nothing in the real core. When part of the record is missing, it says so and gives no verdict.

## Faults found so far

No run so far has sold a seat twice in the real core. Tests, reviews and drills on the running stack found 13 other faults, 5 of them in the auditor. Each has a report with the cause, the fix and a regression test:

- [0001](docs/incidents/0001-auditor-gap-timer.md) The auditor could report a lost event too early.
- [0002](docs/incidents/0002-attack-kit-verdict.md) The attack kit could print `held` while the core was failing.
- [0003](docs/incidents/0003-auditor-blind-behind-open-transaction.md) The auditor could stop seeing new events and still report a clean, fresh check.
- [0004](docs/incidents/0004-auditor-out-of-memory-on-restart.md) The auditor ran out of memory when it restarted on 300,000 events.
- [0005](docs/incidents/0005-violations-the-auditor-could-miss.md) The auditor could forget a violation, count 2 as 1, or miss a ticket that went to the wrong buyer.
- [0006](docs/incidents/0006-altered-token-accepted.md) The core accepted a session token with a changed last character.
- [0007](docs/incidents/0007-spelling-bypassed-the-limit.md) Another spelling of an address got past the limit of requests.
- [0008](docs/incidents/0008-outage-reported-as-a-break.md) The bot counted a restart of the sale as a successful attack.
- [0009](docs/incidents/0009-request-with-two-readings.md) A request that can be read in 2 ways could have made the auditor accuse the core of a mistake it had not made.
- [0010](docs/incidents/0010-broker-restart-erased-the-record.md) A restart of the broker erased the record of 555 requests.
- [0011](docs/incidents/0011-sold-once-without-looking.md) The page called a seat "sold once" without looking whether anybody had bought it.
- [0012](docs/incidents/0012-sale-stopped-after-lost-connections.md) Connections to the database that vanished without a word stopped the sale until somebody restarted it.
- [0013](docs/incidents/0013-clock-set-back-false-alarm.md) A database clock that was set back made the auditor accuse the core.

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

- A seat changes hands in one `UPDATE` that works only if the seat is free or its hold has ended. The same statement writes the event that describes the change. When 200 requests meet at one seat, PostgreSQL lets one of them change the row.
- A purchase is stored before the provider is asked for money. No transaction stays open while the core waits, and a notice that the provider sends by itself is only a reason to ask again.
- The edge is the only public service. It limits requests per address, can switch the challenge off, and records every request that could change something together with its answer. It has no access to the database.
- Kafka carries changes of seats to the live map and the record of the edge to the auditor. If the broker stops, the map falls behind and the sale goes on.

<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/payment-dark.webp">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/payment-light.webp">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/payment-dark.gif">
  <img src="docs/images/payment-light.gif" alt="A visitor lets the page find 2 seats, holds them for 2 minutes and pays through a provider that takes the money and lets the first request hang. The page lists what the sale asked and what the provider said, until the tickets are written.">
</picture>

A purchase with a payment provider that takes the money and does not answer the first request. The buyer is charged once and gets the tickets.

[The architecture](docs/architecture.md) goes into detail, and [prior art](docs/prior-art.md) compares this project with others.

## Decisions

Five of the [17 records](docs/decisions/README.md), each with the alternatives that were rejected:

- [0003](docs/decisions/0003-database-clock-and-clock-free-safety.md) Deadlines come from the clock of the database, and selling a seat reads no clock. A wrong clock can end a hold early or late, but it cannot give a seat 2 owners.
- [0006](docs/decisions/0006-idempotency.md) The key of a request is stored in the transaction that does the work, so a crash cannot leave one without the other.
- [0008](docs/decisions/0008-claim-strategy.md) A guarded `UPDATE` claims the seats. [9 ways to do it](docs/reports/2026-12-23-claim-strategies.md) were compared by what they cost the database.
- [0012](docs/decisions/0012-answers-compared-with-the-database.md) What visitors were told is recorded outside the core and compared with the database.
- [0013](docs/decisions/0013-payments.md) The sale acts on what the payment provider answers. A notice that comes by itself only makes it ask again. Every purchase has to end as paid, failed or refunded.

## Tests

```sh
make test     # Java tests against a real PostgreSQL and Kafka in containers
make faults   # breaks one thing at a time under a busy sale, about 6 minutes
make e2e      # the page in a browser, as a computer and as a phone ("make up" first)
```

[What every test shows](docs/testing.md), and in [decision 0015](docs/decisions/0015-random-orders-histories-and-faults.md) what they cannot reach.

## What it does not do

- There is no public instance. Everything runs on one machine, and nobody has measured yet how many buyers it can take.
- The payment provider is a simulator that was written together with the sale. It misbehaves in the ways somebody thought of, and nobody is charged.
- While the provider is down nobody can buy.
- One person can open many sessions and hold many seats until the holds run out. The limit per address slows this down without preventing it.
- The auditor would not notice a seat that changed without an event as long as no rule is broken.

[All known limitations](docs/limitations.md).

## Not built yet

Stages 0 to 3 of [the plan](docs/plan.md) are done. These parts of it do not exist:

- a waiting room for the start of a sale
- a load test
- Kubernetes and Terraform files
- monitoring with OpenTelemetry, Prometheus and Grafana
- an evidence page, an article and a video

## License

MIT, see [LICENSE](LICENSE). There is also a [security policy](SECURITY.md) and a short guide to [contributing](CONTRIBUTING.md).
