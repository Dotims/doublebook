# 0017. The public API is described by hand, and tests hold it to the description

Date: 2026-12-24. Status: accepted.

## Context

Whoever wants to break the sale without reading its code needs to know what can be sent and what comes back. One address answers all of it, but 4 programs stand behind it: the edge with its live map and its limits, the core, the auditor and the attack service, which has no Spring in it.

The codes of the errors matter as much as the addresses. A client decides by the code whether to repeat a request, to choose another seat or to give up.

## Decision

[`docs/openapi.yaml`](../openapi.yaml) describes the whole public API in OpenAPI 3.1. The edge serves the same file at `/api/v1/openapi.yaml`.

Nobody has to trust that it is up to date, because the tests compare it with real answers. The module `contract` takes a request and its answer and fails if the file does not list the address, the method, the status, the content type or the shape of the body, or if a promised header is missing. A client should ignore a field that it does not know. In these tests such a field is an error, because it means that the description lacks it.

| Who answers | Where the answers are compared |
| --- | --- |
| Core | `ApiContractTest`, every request it sends |
| Edge | every refusal that the edge's tests run into, and the messages of the live map in `LiveMapTest` |
| Attack service | `ServiceTest`, every answer and every step of a race |
| Auditor | the judge tests: its status, and every violation it reports there |

The list of addresses is compared too, in both directions. A request that the core or the edge serves and the file does not list fails the build, and so does one that the file lists and nobody serves.

What is not listed is refused in the same form as every other error: 404 with `NOT_FOUND`, or 405 with `METHOD_NOT_ALLOWED`.

## What turned up on the way

- The errors that the edge writes itself said `charset=ISO-8859-1` in their type. They are UTF-8, and the type has no such parameter.
- An unknown address and a wrong method got Spring Boot's own error document, which has no `code`.
- The attack service sent its errors as plain `application/json` and without a `title`.
- The number of a seat is called `no`. Readers of YAML 1.1 take that word for a boolean, so the file has it in quotes.

## Rejected

- Generating the file from the code. [springdoc-openapi](https://springdoc.org/) works "by examining an application at runtime". Here that would give one document each for 3 applications, and none for the attack service. In the edge a generator would find `/api/v1/**`, which is how the edge passes requests on. The codes of the errors come from exceptions deep in the core, so they would have to be repeated in annotations, and nothing would compare those with the answers.
- Generating the controllers from the file. That keeps the addresses and the types in step, which is the easy part. Whether a refused hold really answers `SEATS_TAKEN` would still need a test.
- Swagger UI on the public address. It is a second front end to ship and to keep patched. Any tool that reads OpenAPI can open the file.

## Consequences

- A new address, field or code has to be described in the same change, or the tests fail.
- An answer that no test provokes is compared with nothing. The tests do not count which of the described answers they have seen.
- A schema cannot say everything. That a repeated request gets the first result again, or that only 1 of 200 buyers gets a hold, is checked by the tests of the sale and by the auditor.

## Tested by

`ContractTest` checks the comparison itself: an answer with a wrong status, type, field, value or code is refused. `DescriptionTest` covers the served file, the addresses of the edge and its refusals.
