<p>
<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/banner-dark-still.svg">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/banner-light-still.svg">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/banner-dark.svg">
  <img src="docs/images/banner-light.svg" width="100%" alt="doublebook: try to sell one seat twice. A stage from above, where 300 people stand in the shape of the name. All of them run for one blue chair, one sits down, and the others walk back.">
</picture>
</p>

[![CI](https://img.shields.io/github/actions/workflow/status/Dotims/doublebook/ci.yml?branch=main&style=flat-square&label=CI&labelColor=2a1121)](https://github.com/Dotims/doublebook/actions/workflows/ci.yml)
[![Java 25](https://img.shields.io/badge/Java-25-f3a48b?style=flat-square&labelColor=2a1121)](docs/decisions/0001-stack-and-versions.md)
[![PostgreSQL 19](https://img.shields.io/badge/PostgreSQL-19-f3a48b?style=flat-square&labelColor=2a1121)](docs/decisions/0001-stack-and-versions.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-f3a48b?style=flat-square&labelColor=2a1121)](LICENSE)

A concert ticket sale in Java that anyone may try to break: get a seat that is already taken, or sell the same seat twice. Behind the page are Java 25, Spring Boot, PostgreSQL 19 and Kafka.

200 buyers ask for one seat in the same moment. One gets it, the others are told why not, and a separate program confirms that it was sold once.

<p>
<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/race-dark-still.webp">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/race-light-still.webp">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/race-dark.webp">
  <img src="docs/images/race-light.webp" alt="A visitor presses the button that sends 200 buyers. They run out of the number 200, which they stood in, to one blue chair in a circle of light. One of them sits down and the words sold once take the place of the number. Further down the page everybody lines up on a scale in milliseconds: 1 got the seat, 14 stood in line and lost, and 185 found it taken. The auditor, a separate program, has read all the answers and found nothing wrong.">
</picture>
</p>

It is hard because a purchase can go wrong between any two steps. Two people pay for the same free seat at once, the payment provider takes the money and never answers, or the connection breaks after the database has said yes and before the buyer hears about it. The auditor, a second program with its own copy of the rules, checks every second whether the sale got all of this right.

## What has been checked

<table>
  <tr>
    <td width="180"><img src="docs/images/rules/owner.svg" width="160" alt="Seen from above: one person sits on the chair, seven stand around it"></td>
    <td><b>A seat has one owner</b><br>200 buyers ask for one seat at once. A random scheduler overlaps up to 4 requests and picks after every SQL statement whose turn is next.<br><a href="core/src/test/java/dev/doublebook/core/payment/InterleavingTest.java">InterleavingTest</a>, attack <a href="docs/reports/2026-12-24-attack-kit.md">race-one-seat</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/money.svg" width="160" alt="A coin and a ticket lie on a counter between two people"></td>
    <td><b>Money and tickets agree</b><br>The provider takes the money and goes silent, takes half of it, or reports it 5 times, late or in the wrong order.<br><a href="core/src/test/java/dev/doublebook/core/payment/PaymentTest.java">PaymentTest</a>, <a href="lab/src/test/java/dev/doublebook/lab/MoneyJudgeTest.java">MoneyJudgeTest</a>, <a href="docs/reports/2026-12-24-attack-kit.md">7 of the attacks</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/repeat.svg" width="160" alt="Four pale copies of a walking person behind the real one"></td>
    <td><b>A repeated request counts once</b><br>One request is sent 50 times. Buyers hang up before the answer and ask again.<br>Attacks <a href="docs/reports/2026-12-24-attack-kit.md">replay and connection-abort</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/token.svg" width="160" alt="The owner sits on the chair, a stranger holds a ticket that is crossed out"></td>
    <td><b>Only the owner can use a hold</b><br>A stranger's token and 6 altered ones.<br>Attack <a href="docs/reports/2026-12-24-attack-kit.md">steal-hold</a>, <a href="docs/incidents/0006-altered-token-accepted.md">incident 0006</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/clock.svg" width="160" alt="The shadow of the chair is the hand of a clock"></td>
    <td><b>A hold ends on time</b><br>One buyer pays in the last moment while others wait for the seat. Another one keeps asking for the same seat.<br>Attacks <a href="docs/reports/2026-12-24-attack-kit.md">expired-hold-race and rehold-loop</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/truth.svg" width="160" alt="The ticket in the hand of a buyer equals the ticket in the books"></td>
    <td><b>Buyers are told the truth</b><br>Every hold, ticket and release that somebody was promised is compared with the database.<br><a href="lab/src/test/java/dev/doublebook/lab/WireJudgeTest.java">WireJudgeTest</a>, attack <a href="docs/reports/2026-12-24-attack-kit.md">random-crowd</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/recover.svg" width="160" alt="Half of the floor is dark, and a buyer walks on to the chair"></td>
    <td><b>The sale recovers by itself</b><br>11 faults while 16 buyers fight over 12 seats, such as a killed database, a silent network or a clock that jumps.<br><a href="lab/src/test/java/dev/doublebook/attacker/FaultTest.java">FaultTest</a>, <a href="docs/incidents/0012-sale-stopped-after-lost-connections.md">incident 0012</a></td>
  </tr>
  <tr>
    <td width="180"><img src="docs/images/rules/break.svg" width="160" alt="A magnifying glass over a chair with two people on it"></td>
    <td><b>The auditor notices a break</b><br>A core that is broken on purpose, 11 kinds of damage to a good one, and 10 more in its books.<br><a href="lab/src/test/java/dev/doublebook/lab/JudgeTest.java">JudgeTest</a>, <a href="lab/src/test/java/dev/doublebook/lab/WireJudgeTest.java">WireJudgeTest</a>, <a href="lab/src/test/java/dev/doublebook/lab/MoneyChecksTest.java">MoneyChecksTest</a></td>
  </tr>
</table>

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

<p>
<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/hall-dark-still.webp">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/hall-light-still.webp">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/hall-dark.webp">
  <img src="docs/images/hall-light.webp" alt="A seat map from above: 5,000 seats in five sections around a stage. Seats change as simulated buyers hold them, give them back or buy them, and the counters above the map follow. A click opens section C, and the view moves in until you can see who sits on every seat that is sold.">
</picture>
</p>

The live map of the hall at real speed, while about 11 simulated buyers a second come and go.

## The auditor

The auditor runs in a process of its own and can only read the tables of the sale. It shares no code with the core, and the build fails if it ever depends on it. Every second it runs 23 checks: 8 look for broken rules in the database, 10 compare what buyers were told with the database, and 5 compare the tickets with the books of the payment provider. It also replays the history of every seat through its own model. When a rule is broken, it keeps a copy of the evidence and writes a draft of the incident report.

`make judge` tests the auditor itself. It runs the same race against a core that first looks whether a seat is free and then takes it. The auditor has to report the double sale there, and nothing in the real core. When part of the record is missing, it says so and gives no verdict.

## Faults found so far

No run so far has sold a seat twice in the real core. Tests, reviews and drills on the running stack found 14 other faults, 5 of them in the auditor. Each has a report with the cause, the fix and a regression test:

- [0003](docs/incidents/0003-auditor-blind-behind-open-transaction.md) The auditor could stop seeing new events and still report a clean, fresh check.
- [0006](docs/incidents/0006-altered-token-accepted.md) The core accepted a session token with a changed last character.
- [0010](docs/incidents/0010-broker-restart-erased-the-record.md) A restart of the broker erased the record of 555 requests.
- [0011](docs/incidents/0011-sold-once-without-looking.md) The page called a seat "sold once" without looking whether anybody had bought it.
- [0012](docs/incidents/0012-sale-stopped-after-lost-connections.md) Connections to the database that vanished without a word stopped the sale until somebody restarted it.

<details>
<summary>The other 9 reports</summary>
<br>

- [0001](docs/incidents/0001-auditor-gap-timer.md) The auditor could report a lost event too early.
- [0002](docs/incidents/0002-attack-kit-verdict.md) The attack kit could print `held` while the core was failing.
- [0004](docs/incidents/0004-auditor-out-of-memory-on-restart.md) The auditor ran out of memory when it restarted on 300,000 events.
- [0005](docs/incidents/0005-violations-the-auditor-could-miss.md) The auditor could forget a violation, count 2 as 1, or miss a ticket that went to the wrong buyer.
- [0007](docs/incidents/0007-spelling-bypassed-the-limit.md) Another spelling of an address got past the limit of requests.
- [0008](docs/incidents/0008-outage-reported-as-a-break.md) The bot counted a restart of the sale as a successful attack.
- [0009](docs/incidents/0009-request-with-two-readings.md) A request that can be read in 2 ways could have made the auditor accuse the core of a mistake it had not made.
- [0013](docs/incidents/0013-clock-set-back-false-alarm.md) A database clock that was set back made the auditor accuse the core.
- [0014](docs/incidents/0014-light-switch-did-nothing.md) The light switch of the page changed its own label and no colour.

</details>

## How it works

<p>
<picture>
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/plan-still.svg">
  <img src="docs/images/plan.svg" width="100%" alt="The services as rooms of a theatre. Visitors and the attack service stand in front of the same door, the edge, which limits requests and keeps a record. Behind it is the core with one chair, where one guarded UPDATE decides who gets the seat. The core writes the seat and its event into PostgreSQL 19 in one statement and sends orders to the payment provider, a house of its own that keeps its own ledger and sends signed notices back to the door. Kafka is a belt with two lanes: changes of seats go to the live map at the door, and the recorded answers go to the auditor. The auditor looks at the database through glass, compares it with the answers and the ledger, and keeps the evidence.">
</picture>
</p>

- A seat changes hands in one `UPDATE` that works only if the seat is free or its hold has ended. The same statement writes the event that describes the change. When 200 requests meet at one seat, PostgreSQL lets one of them change the row.
- A purchase is stored before the provider is asked for money. No transaction stays open while the core waits, and a notice that the provider sends by itself is only a reason to ask again.
- The edge is the only public service. It limits requests per address, can switch the challenge off, and records every request that could change something together with its answer. It has no access to the database.
- Kafka carries changes of seats to the live map and the record of the edge to the auditor. If the broker stops, the map falls behind and the sale goes on.

<p>
<picture>
  <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="docs/images/payment-dark-still.webp">
  <source media="(prefers-reduced-motion: reduce)" srcset="docs/images/payment-light-still.webp">
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/payment-dark.webp">
  <img src="docs/images/payment-light.webp" alt="A visitor lets the page find 2 seats, holds them for 2 minutes and pays through a provider that takes the money and lets the first request hang. The page lists what the sale asked and what the provider said, each with its time, until two tickets come out of a slot.">
</picture>
</p>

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
