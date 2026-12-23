# 0005. Session tokens without a security framework

Date: 2026-12-23. Status: accepted.

## Context

Visitors are anonymous. There are no accounts and the service stores no personal data, yet every hold and purchase needs an owner, and forging an owner is one of the attacks the challenge invites.

## Decision

`POST /api/v1/sessions` creates a buyer with a generated pseudonym and returns a bearer token:

```
base64url(buyerId ":" expiryEpochSeconds) "." base64url(HMAC-SHA256(secret, payload))
```

`TokenService` rebuilds the token it would have issued for that payload, compares the text in constant time and then checks the expiry. A token therefore has exactly 1 valid spelling ([incident 0006](../incidents/0006-altered-token-accepted.md)). The secret comes from the environment, must be at least 32 bytes long, and the service does not start without it. The buyer id taken from the token is part of the `WHERE` clause of every write, so a valid token for one buyer gives no access to another buyer's hold.

## Rejected

- Spring Security with JWT. It adds a filter chain and a token library for one use case with two fields. JWT also lets the token name its own algorithm, which is a known source of verification bugs. Here the algorithm is fixed in code.
- Server-side sessions in the database or Redis. Every request would need a lookup, and the only thing gained is revocation, which a throwaway pseudonymous buyer does not need.
- Cookies. The API is used by a command-line kit and a bot as much as by a browser, and a bearer header avoids cross-site request forgery questions.

## Consequences

- A token cannot be revoked before it expires (12 hours by default). Rotating the secret invalidates all of them at once.
- All core instances share one secret.
- The token code is about 60 lines and is covered by the `steal-hold` attack scenario. If real accounts ever appear, this decision should be replaced by a standard protocol.
