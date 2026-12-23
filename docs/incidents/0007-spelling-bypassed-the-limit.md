# 0007: another spelling of an address got past the limit

- Date: 2026-12-23
- Where: `edge`, `Guard` and `ProxyController`
- Effect: requests that the limit per address never counted. Found while the edge was being written, before it was merged.

## What was wrong

The limit applied to paths that start with `/api/`. The address `/%61pi/v1/events` means the same, because `%61` is the letter `a`. Spring decodes a path before it chooses a handler, and the limit compared the raw text. Such a request was passed on and answered, and it was never counted. One visitor could have sent as many requests as the machine can take.

The edge also passed a path on exactly as the visitor had written it. `/api/v1/../../actuator/health` starts like a public address, so the core received it. That did no harm, because the core answers 404 to a path with dots in it. But the list of public addresses would have depended on how the core reads a path, and the next version of its web server could read it differently.

## How it was found

By tests that ask for such addresses. 6 spellings reached the stub that stands in for the core:

```
[FAILED] ProxyTest [1] path = "/api/v1/../../actuator/health"
[FAILED] ProxyTest [2] path = "/api/v1/%2e%2e/%2e%2e/actuator/health"
[FAILED] ProxyTest [3] path = "/api/v1/events/..;/..;/actuator/health"
[FAILED] ProxyTest [4] path = "/%61pi/v1/events"
[FAILED] ProxyTest [5] path = "/api/v1//events"
[FAILED] ProxyTest [6] path = "/api/v1/events;a=b"
```

The test of the limit did not start in that run, because its setup was wrong. It was run against the first version of the limit later. In the test an address may send 5 requests at once. 12 went through, and none was refused as one too many:

```
[FAILED] GuardTest anotherSpellingOfThePathIsCountedToo()
    java.lang.AssertionError:
    Expecting ArrayList:
      [404, 404, 404, 404, 404, 404, 404, 404, 404, 404, 404, 404]
    to contain:
      [429]
```

The 404s come from the other half of the fix, which was already in place by then.

## Cause

Two parts of the edge read the same address in different ways. One looked at the text, the other at its meaning.

## Fix

- The limit counts every request, whatever its path is.
- A path is passed on only if it consists of plain segments: letters, digits and hyphens between single slashes. Everything else gets a 404 from the edge. No address of the API needs more than that.

## Regression tests

`GuardTest.anotherSpellingOfThePathIsCountedToo` sends more requests than the limit allows, under 2 other spellings. `ProxyTest.onlyPlainPathsReachTheCore` asks for the 6 addresses above and checks that the core has seen none of them.
