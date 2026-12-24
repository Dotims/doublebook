# 0012. What visitors were told is compared with the database

Date: 2026-12-23. Status: accepted.

## Context

Until now the auditor looked only at the database. It notices a seat with 2 tickets. It cannot notice a buyer who was told "you have seat 12" about a ticket that was never stored, a repeated request with a second effect, or a token that worked although nobody was given it. For that it needs requests and answers in a record that the core did not write. The edge keeps one ([decision 0011](0011-edge.md)).

## Decision

1. The auditor reads the topic `wire-log` and stores every answer that promises something: a hold, the tickets of a purchase, a release. Refusals are only counted. The same answer to the same request is stored once, so 2 rows for one key mean 2 different results. Of a session it stores the hash of the token, the buyer and the expiry.
2. 10 SQL checks join the stored answers with the core's tables. They run every second over everything that is stored, old answers included. A ticket that disappears an hour after the answer, because a standby without the last commits took over, is found as well. An answer is deleted together with its event.
3. The auditor knows what it has not seen. The edge numbers its attempts from 1, and once a second it writes how many there are. A gap gets 10 seconds to close, because lines from 6 partitions arrive out of order. After that the missing attempts are counted in public. If the auditor has not read everything up to 10 seconds ago, it calls itself blind. An edge that writes nothing for 60 seconds, without having closed its log, is counted as lost.
4. Answers, counts and the position in the topic are written in 1 transaction, and every number of an edge counts once. After a crash of the auditor nothing is skipped or counted twice. If the broker loses the end of its log, the auditor reads what is left from the beginning.
5. A doubt is never an accusation. The next section lists the doubts.

| Check | Rule | It fails when |
| --- | --- | --- |
| `two-tickets-for-a-seat` | I1 | visitors were told about 2 different tickets for one seat |
| `answer-does-not-fit` | I7 | the answer names another hold, event or seat than the request |
| `key-with-two-results` | I7 | 2 requests with one session and one key got different results |
| `owner-differs` | I8 | the hold or ticket belongs to another buyer than the session |
| `session-never-issued` | I8 | a token worked that no edge has handed out |
| `session-expired` | I8 | a token worked after its expiry |
| `hold-not-in-database` | I11 | the hold does not exist, or not for these seats |
| `ticket-not-in-database` | I11 | the ticket does not exist, or not for this seat and purchase |
| `purchase-not-in-database` | I11 | the purchase does not exist, or not for this hold |
| `release-not-in-database` | I11 | the hold was not released |

## When the auditor stays silent

A false accusation would hurt this project more than a late one, because the counter is public.

- An answer counts only if its event exists and is older than the answer. Otherwise the event was deleted, or the database was set up again under an old topic.
- A token counts as never issued only while the record is complete. A lost line may have been the session, so this one check stays silent for 13 hours after any loss. A session lives for 12. It also waits 10 seconds, because the clocks of 2 edges may differ.
- A request that the auditor cannot read is counted as unchecked. The core and the edge refuse requests that can be read in 2 ways ([incident 0009](../incidents/0009-request-with-two-readings.md)).

## Rejected

- Judging every line once, when it is read. It is cheaper, and it would miss a commit that is lost after the answer. That is the failure I11 is about.
- Comparing inside the edge while the request is served. The edge would need access to the database, and it would look before anything had time to go wrong.
- A consumer group with its position in the broker. The position and the answers would be stored in 2 systems, and a crash between the 2 would count lines twice or not at all.
- Storing every request. In a race of 200 buyers 199 are refused, and a refusal promises nothing.

## Consequences

- Nobody checks whether a refusal was right. A core that refuses everybody passes every check. It also sells nothing.
- An effect that no recorded request explains goes unnoticed if its answer never arrived. To find it, the auditor would have to store unanswered attempts as well. This is on the list of [limitations](../limitations.md).
- The core has to be unreachable except through the edge. A session created at the core directly would be reported as never issued, which is what it is.
- An edge takes no attempts until the broker has confirmed the first line of its log. After that an outage of the broker stops nothing. The auditor is blind for as long as it lasts, and lines that got lost show up as missing.

## Tested by

`WireJudgeTest` runs the real core on a real PostgreSQL and a real Kafka and breaks 11 things behind its back, at least one for every check, each caught by exactly the checks that should catch it. The same class covers a restart, a failed write, a second auditor, a stopped broker, and a log that was cut, replaced or deleted. `EdgeLogTest` covers the counting and `WireParserTest` the reading. `docs/spec/wire-log.jsonl` has an example of every line. The tests of the edge and of the auditor read that file, because the 2 share no code.
