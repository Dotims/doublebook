# 0010: a restart of the broker erased part of the record

- Date: 2026-12-23
- Where: `edge`, `WireLog`
- Effect: 555 requests of a drill left no record. The sale was not affected, and the auditor counted them as missing. But the record of requests is evidence, and a routine restart of the broker made a hole in it. After a loss one of the auditor's checks also stays silent for 13 hours, because the lost line may have been a session.

## What happened

The broker was stopped for about 20 seconds while the bot and a few simulated buyers used the sale. The sale went on, and the auditor called itself blind after about 15 seconds. The broker came back, and the requests of that time never arrived. This is what the auditor said before and after:

```
19:40:58 blind=True attempts=243 missing=0
19:41:29 blind=False attempts=318 missing=555
```

## Cause

The edge gives a line to the Kafka client, which keeps it in memory until the broker has taken it. Decision 0011 relied on that for short outages. [Since version 4.0](https://github.com/apache/kafka/blob/4.0/clients/src/main/java/org/apache/kafka/clients/CommonClientConfigs.java#L235) the client by default forgets what it knows about a topic when it has lost every broker, and it asks again when one is back. Until then it has no partition to put a line into, so it refuses the line. The edge waits at most 50 ms for the client, so lines were lost for as long as the broker was away:

```
[Producer clientId=producer-1] Rebootstrapping with [kafka/172.22.0.2:9092]
Wire log is losing records, 1 so far: org.apache.kafka.common.errors.TimeoutException: Topic wire-log not present in metadata after 50 ms.
```

## How it was found

By the drill on the running stack. A test for an outage existed and passed, but it froze the broker. A frozen broker keeps its connections open, and the client does not notice that anything is wrong. The test now does both, and the restart failed on the code of that time:

```
[SUCCESSFUL] ProxyTest [1] outage = FROZEN
[FAILED] ProxyTest [2] outage = RESTARTED
```

## Fix

- The client keeps what it knows about the topic (`metadata.recovery.strategy=none`). The address of the broker is fixed, so there is nothing new to learn after an outage.
- A line waits for up to 10 minutes. The default is 2.

The same drill with the fix ended with 0 missing requests. Within 15 seconds of the restart the number of requests that the auditor had read went from 233 to 648.

A second drill replaced the broker with an empty one, as after a lost disk. The auditor was blind for about 10 seconds. Then it counted 58 requests as missing, which are the lines that the old broker took with it. The live map showed 31 wrong seats until the edge started again from a snapshot, about 15 seconds after the switch. No service had to be restarted.

Lines still wait in the memory of the edge, 32 MB at most. If the edge stops during an outage, or if the outage lasts longer than 10 minutes, they are lost and the auditor counts them.

## Regression test

`ProxyTest.outageOfTheBrokerDelaysTheLogAndNotTheVisitor` sends 20 requests while the broker is frozen, and 20 while it is stopped and then started again. Every visitor gets the answer in time, and every request is in the record afterwards.
