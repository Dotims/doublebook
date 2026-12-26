# Incidents

No run so far has sold a seat twice in the real core. Every flaw found in merged code, in the core as well as in the judge, the attack kit, the edge or the page, gets a report with the cause, the fix and a regression test.

| # | What | Found by |
| --- | --- | --- |
| [0001](0001-auditor-gap-timer.md) | The auditor could report a lost event too early. A false alarm that no run triggered. | unit test |
| [0002](0002-attack-kit-verdict.md) | The attack kit could print `held` while the core was failing. | review, then a test |
| [0003](0003-auditor-blind-behind-open-transaction.md) | The auditor could stop seeing new events and still report a clean, fresh check. | review, then a test |
| [0004](0004-auditor-out-of-memory-on-restart.md) | The auditor ran out of memory when it restarted on 300,000 events. | review, then a run in its container |
| [0005](0005-violations-the-auditor-could-miss.md) | The auditor could forget a violation, count 2 as 1, or miss a ticket issued to the wrong buyer. | review, then tests |
| [0006](0006-altered-token-accepted.md) | The core accepted a session token with a changed last character. It gave no extra access, but invariant I8 forbids it. | review, then a test |
| [0007](0007-spelling-bypassed-the-limit.md) | Another spelling of an address got past the limit of requests per address. | tests of the edge |
| [0008](0008-outage-reported-as-a-break.md) | The bot counted a restart of the edge as a successful attack. | the counter on the page |
| [0009](0009-request-with-two-readings.md) | Some requests could be read in 2 ways, so a visitor could have made the auditor accuse the core falsely. | tests, before the merge |
| [0010](0010-broker-restart-erased-the-record.md) | A restart of the broker erased the record of 555 requests. | a drill on the running stack |
| [0011](0011-sold-once-without-looking.md) | The page called a seat "sold once" without looking whether anybody had bought it. | a drill on the running stack |
| [0012](0012-sale-stopped-after-lost-connections.md) | When the network dropped the connections to the database without closing them, the sale stopped until a restart. Nothing was sold twice, because nothing was sold at all. | fault test |
| [0013](0013-clock-set-back-false-alarm.md) | After the clock of the database had been set back, the auditor reported legal takeovers of expired holds as violations. A false alarm that only a test has seen. | fault test |
| [0014](0014-light-switch-did-nothing.md) | The light switch of the page changed its own label and no colour, because the build had rewritten the colours. | the test of another change |
