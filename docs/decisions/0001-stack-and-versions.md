# 0001. Stack and versions

Date: 2026-12-23. Status: accepted.

## Context

The project has to stay current for a few years and must build without system-wide installs. Versions were read from the vendors' own endpoints on the date above.

## Decision

| Part | Choice | Source |
| --- | --- | --- |
| Language | Java 25, the latest LTS | `api.adoptium.net/v3/info/available_releases` |
| Framework | Spring Boot 4.2.1, the current line, open source support until 2027-12-31 | `api.spring.io/projects/spring-boot` |
| Database | PostgreSQL 19.0 | `postgresql.org/versions.json` |
| Build | Gradle 9.9.4 through the wrapper | `services.gradle.org/versions/current` |
| Tests | JUnit 6.1, Testcontainers 2.0 | Spring Boot 4.2 managed versions |

SQL on the sale path is written by hand through `JdbcClient`, because the point of the project is that every statement and every lock is visible.

## Rejected

- Java 27. It is newer but not an LTS release.
- PostgreSQL 18. It is the safer choice a month after 19.0, but 19 adds `INSERT ... ON CONFLICT DO SELECT` and the `pg_stat_lock` view, which the idempotency path and the lock measurements can use. If the driver or Flyway turn out to misbehave on 19, the fallback is 18.7.
- JPA and Hibernate. The catalog is too small to need an ORM, and on the sale path an ORM would hide the statements this project is about.
- Maven. Either tool would do. Gradle was chosen for the separate source sets and cached test tasks that the broken build and the fault tests need.

## Consequences

Some libraries lag behind new platform versions. Known on this date: `typescript-eslint` 8.77 declares support only up to TypeScript 6.0 while TypeScript is at 7.1. The front end in stage 2 has to pick its linter with that in mind.
