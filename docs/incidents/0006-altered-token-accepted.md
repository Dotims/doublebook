# 0006: an altered session token was accepted

- Date: 2026-12-23
- Where: `core`, `TokenService`
- Effect: a session token whose last character had been changed could still be used. It gave the same access as the original and nothing more. Invariant I8 says that an altered token has no effect, so this was a break of the written contract, the first one found in the core.

## What was wrong

A token has 2 parts in base64: the buyer with the expiry time, and a signature. The last character of each part carries 2 bits that belong to no byte, and a base64 decoder ignores them. The service decoded both parts and compared bytes, so 4 spellings of the last character in each part meant the same token. A trailing `=` was accepted as well.

Nobody could become another buyer or extend a session this way. It would have hurt later: anything that recognises a token by its text, such as a request limit or a block list, could have been avoided by changing one letter.

## How it was found

An independent review read the code. The attack kit had missed it, because it damaged tokens at the first character and in the middle. The test changes the last character of each part:

```
ApiContractTest > tokenHasOnlyOneValidSpelling() FAILED
    expected: "401 UNAUTHORIZED"
     but was: "200 "
```

## Cause

The signature was checked after decoding. The check answered "is this the right signature" and not "is this the token I issued".

## Fix

The service now builds the token it would have issued for that buyer and expiry time and compares the text in constant time. Every token has exactly 1 valid spelling.

The same change closed 2 smaller gaps. A token whose buyer no longer exists, for example after a purge, gets a 401 where it used to get a 500. A request body far larger than any valid one is refused before it is read to the end.

## Regression tests

`ApiContractTest` has a test for each of the 3 cases. The `steal-hold` attack now also changes the last character of both parts.
