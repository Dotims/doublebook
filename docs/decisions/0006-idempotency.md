# 0006. Idempotency keys stored with the effect

Date: 2026-12-23. Status: accepted.

## Context

Clients retry after timeouts, and an attacker sends the same request many times in parallel. A repeated request must not create a second hold or a second purchase (invariant I7).

## Decision

Requests that change state carry an `Idempotency-Key` header. Inside the transaction that performs the effect, the first statement inserts a row keyed by `(buyer_id, key)` with the operation name and a SHA-256 hash of the request. The last statement stores the id of the created resource in that row.

- A second request with the same key blocks on the primary key until the first transaction ends. If the first committed, the second finds the row and returns the same resource, read again from the database, with status 200 and the header `Idempotent-Replay: true`. If the first rolled back, the row is gone and the second runs as a first attempt.
- The same key with a different operation or body gets 422 and has no effect.
- A failed attempt rolls back together with its key, so failures are not remembered.

## Rejected

- Storing the response body and replaying it byte for byte. It would also remember failures, so one transient error would become the permanent answer for that key, and it stores payloads the service otherwise does not need to keep.
- A key in Redis with `SET NX` and a time to live. The key and the effect would live in two systems, and a crash between the two writes leaves either an effect without a key or a key without an effect.
- Relying only on natural uniqueness. `purchase.hold_id` is unique and stays as a second line of defence for checkout, but creating a hold has no natural key.

## Consequences

- A replay returns the current state of the resource. A hold that has expired since the first call is reported as expired.
- Keys are scoped to a buyer, so two buyers may use the same key.
- Rows stay until the purge of old data removes their buyer ([decision 0009](0009-event-lifetime.md)).
