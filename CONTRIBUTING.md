# Contributing

- Java 25 and Docker are required. `make test` runs everything.
- `make fmt` formats the sources. The build fails on unformatted code.
- A change to the sale path needs a test that fails without it. A change to an invariant starts in `docs/spec/invariants.md`.
- The `auditor` module must not depend on `core`. The build enforces it.
- Decisions with rejected alternatives go to `docs/decisions/`, found bugs go to `docs/incidents/`.
