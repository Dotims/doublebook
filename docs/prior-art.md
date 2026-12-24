# Prior art

Checked on 2026-12-23 by opening each page. The search was in English and took about 15 minutes, so the conclusion is "not found", which is weaker than "does not exist".

## Closest projects

| Project | What it is | What it lacks compared to this one |
| --- | --- | --- |
| [WorldSeat](https://worldseat.vercel.app) | Hosted ticket on-sale demo with a "Break it" button and a witness that rebuilds the truth from committed history ([write-up, 2026-06-21](https://dev.to/hokutoman00/a-jepsen-lite-witness-prove-sold-once-from-committed-history-not-app-hope-53gj)). Same domain and the same judging idea. | The attack is a canned button with no public API, the witness runs on demand, and there is no attack bot, incident report or regression test. |
| [Kavach](https://github.com/l72683876-beep/kavach-engine) | Go reservation engine for flash sales. Its README reports 784,187 requests in one suite and 0 duplicate seats, and 2,351,619 requests in total. | The numbers come from its own benchmark and a verifier in the same repository. No challenge and no live auditor. |
| [Flit "Police and Tiff"](https://play.agentflit.com) | A fictional bank that AI agents try to rob, with a public scoreboard. | It measures a fraud detector that is expected to lose sometimes. It does not state invariants and publishes no incident reports. |
| [Pydantic Hack Monty](https://pydantic.dev/articles/hack-monty-postmortem.md) | Public challenge to escape a Python sandbox, with a post-mortem and a fix published on 2026-05-07. | The target is a sandbox, the rounds had cash prizes and are closed. |
| [TigerBeetle consensus challenge](https://github.com/tigerbeetle/viewstamped-replication-made-famous) | Bug hunt on a financial database's consensus, from 2021-09-11 to 2022-11-30. | Participants ran a simulator locally and the maintainers judged reports by hand. |
| [TigerBeetle VOPR](https://docs.tigerbeetle.com/concepts/safety/) | A simulator that fuzzes the database around the clock. | It is the model for the attack bot here, but outsiders watch it and do not attack. |

## Related method

- [Hermitage](https://github.com/ept/hermitage) and PostgreSQL's [isolationtester](https://github.com/postgres/postgres/blob/master/src/test/isolation/README) run scripted interleavings of transactions against real databases. The article planned for stage 6, which is not written, would use the same method and replay recorded traces in the browser.
- Interactive explainers of isolation levels exist, for example from [Solita](https://dev.solita.fi/2026/02/13/postgresql-isolation-levels.html) and [PlanetScale](https://planetscale.com/blog/database-transactions). They are built on simulators.
- [Jepsen](https://jepsen.io/analyses) lists analyses of databases, queues and coordination services. None of them is a ticketing or booking application.

## Why there is no prize

Turso retired its data-corruption bounty on 2026-05-12 and gave the volume of machine-generated reports as the reason ([announcement](https://turso.tech/blog/the-wonders-of-ai); the page blocked direct fetching and was read through a reader proxy). Here no person judges a report. The auditor either records a violation or it does not.

## GitHub search

The GitHub search API returned 5,094 repositories for "seckill" on 2026-12-23. The term also matches purchase bots, so the count is an upper bound for sale back ends.
