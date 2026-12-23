# 0009: one request with two readings

- Date: 2026-12-23
- Where: `core` and `edge`
- Effect: a visitor could have made the auditor accuse the core of a mistake that it had not made. Found while the comparison of answers was being written, before it was merged.

## What was wrong

The auditor compares what a visitor asked for with what the answer gave them. It reads the request from the record of the edge, and the core has read the same request on its own. Some requests could be read in 2 ways:

- `{"seats":[1],"seats":[2]}` names a field twice. The core used one of them, and another program may use the other.
- `{"seats":[1.9]}` and `{"seats":["1"]}` were accepted as seat 1.
- `/api/v1/events/0x10/holds` was accepted as event 16.
- A body in UTF-16, or in the encoding that its `Content-Type` named, was passed on as it was. A JSON library can read such a body. The record is text in UTF-8, so it would have kept something else.

The core would have answered correctly by its own reading. The auditor would have seen an answer that does not fit the request, and the public counter would have shown a violation that never happened.

## How it was found

While writing the auditor's reader of requests, by asking for every field whether the core could understand it differently. The tests failed on the code of that time:

```
[FAILED] ApiContractTest eventNumberHasOneSpelling()
[FAILED] ApiContractTest [1] body = "{\"seats\":[1],\"seats\":[2]}"
[FAILED] ApiContractTest [3] body = "{\"seats\":[\"1\"]}"
[FAILED] ApiContractTest [4] body = "{\"seats\":[1.9]}"
[FAILED] ProxyTest bodyThatTheLogCannotKeepNeverReachesTheCore()
[FAILED] ProxyTest visitorCannotChooseTheEncodingInWhichTheCoreReads()
```

## Cause

The same as in [incident 0007](0007-spelling-bypassed-the-limit.md): 2 programs read one text and nothing made sure that they read the same thing. The settings that allowed it are the defaults of the framework.

## Fix

- The core refuses a repeated field, a fraction, and a text or a boolean in the place of a seat number. An event number consists of digits.
- The edge refuses a body that is not text in UTF-8 and passes `Content-Type` on without parameters.
- A request that the auditor still cannot read is no evidence. It is counted as unchecked and never as a violation.
- The core ignores the `Idempotency-Key` of a release, so the auditor ignores it too. Otherwise a visitor could use one key for a hold and for its release and get "2 results for one key".

## Regression tests

`ApiContractTest.bodyWithMoreThanOneReadingIsRefused` with 5 bodies, `ApiContractTest.eventNumberHasOneSpelling`, the 2 tests of `ProxyTest` above, and in `WireParserTest` the legal spellings that both sides have to understand, a request that cannot be read, and the key of a release.
