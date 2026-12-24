# Contributing

- Java 25, Node 22.12 or newer and Docker are required. `make ci` runs what the pipeline runs. `make e2e` tests the page in a browser and needs a running stack (`make up`). `make faults` breaks the core, the database, the broker and the network under a busy sale, which takes about 6 minutes.
- `make fmt` formats the sources. The build fails on unformatted code.
- A change to the sale path needs a test that fails without it. A change to an invariant starts in `docs/spec/invariants.md`.
- The `auditor` module must not depend on `core`. The build enforces it.
- Decisions with rejected alternatives go to `docs/decisions/`, found bugs go to `docs/incidents/`.
