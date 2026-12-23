# doublebook

A concert ticket sale engine that anyone may try to break: buy a taken seat, or the same seat twice. An independent auditor checks the written invariants while the sale runs, and every successful break becomes a public report with a fix and a regression test.

Status: under construction. Stage 1 of the [plan](docs/plan.md) is in progress. There are no measured results yet, so this file makes no performance claims.

- [Invariants](docs/spec/invariants.md): what the system promises and how each promise is enforced, audited and attacked.
- [Architecture](docs/architecture.md)
- [Prior art](docs/prior-art.md)
- [Decisions](docs/decisions/)

## License

MIT, see [LICENSE](LICENSE).
