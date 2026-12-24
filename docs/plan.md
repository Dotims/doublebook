# Plan

Each stage ends with green gates (build, tests, formatter, live check) and a fast-forward merge to `main`. `main` is always a state that can be shown. Stages 0 to 3 are done. Stages 4 to 7 are not built, apart from the GitHub Actions of stage 5 and the README of stage 6.

| Stage | Delivers | Exit check |
| --- | --- | --- |
| 0 | Version check, prior-art review, invariants, this plan. | Documents in `docs/`. |
| 1 | Sale core (holds, checkout, tickets, idempotency, ownership), independent auditor, attack kit, a deliberately broken build that the auditor catches. | `make attack` prints 0 violations on the real core, and the judge test fails the broken core on I1 and I2. |
| 2 | Events through a transactional outbox to Kafka, edge service (wire log, live seat map), web front end with seat map, purchase flow and attack console. | A visitor runs a 200-way race from the browser and sees who won and why. |
| 3 | Payments as a saga against a hostile provider simulator, refunds, comparison with the provider's ledger, fault injection, property tests with random interleavings, client histories checked against the seat model. | Fault suite passes, I4, I5 and I9 are audited. |
| 4 | Waiting room with fairness audit, load test of a sale start. | Measured throughput and p50, p95, p99 with 0 double sales confirmed by the auditor. |
| 5 | Kubernetes manifests checked on kind, Terraform for AWS checked without credentials, OpenTelemetry, Prometheus, Grafana dashboards, GitHub Actions. | `make ci` runs the same steps locally. |
| 6 | Evidence page, article with a simulation that replays traces recorded from a real PostgreSQL, README, short video. | Every number on the page is generated from data in the repository. |
| 7 | Review and polish. | Independent review findings closed. |

## Order inside stage 1

1. Gradle build, schema, sessions, claim and release of seats.
2. Checkout with an in-process payment stub that calls the same settlement code the webhook will call in stage 3.
3. Auditor: state checks in SQL, seat model over the event table, evidence freeze, incident draft.
4. Broken build (`lab` module) and the judge test.
5. Attack kit, compose file, one-command run.
6. Measured comparison of claim strategies and its decision record.
7. Lifetime of an event, deletion of old data and a limit for attack runs.
