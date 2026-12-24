# Attack kit run, 2026-12-24

One run of the 16 attacks against the local stack. It shows that the real core held and that the auditor agreed. It says nothing about speed: the machine was busy and the stack ran in small containers.

## Setup

| | |
| --- | --- |
| Date | 2026-12-24, 02:37 local time |
| Machine | laptop, Intel Core i7-8850H (6 cores, 12 threads), 31 GB RAM, Linux 7.3.8 |
| Load average at the start | 22.4 (other work was running) |
| Stack | PostgreSQL 19.0 (512 MB, 1.5 CPU), Kafka 4.4.0 (512 MB, 1 CPU), core (512 MB, 2 CPU), auditor (384 MB, 1 CPU), payment simulator (192 MB, 0.5 CPU), edge (512 MB, 1.5 CPU), attack service (256 MB, 1 CPU) |
| Runtime | Java 25 (Eclipse Temurin), Spring Boot 4.2.1 |
| Attack kit | in a container of its own (256 MB, 1 CPU), through the edge |
| Database | Created a minute earlier. The bot and a few simulated buyers were using it |
| Code | the tree of the commit that last changed this file |

## Commands

```sh
make up
make attack
```

For this run the freshly built programs were mounted into images built the evening before. `make up` builds them into new ones.

## Output

```
race-one-seat          held     1 holds granted of 200, 1 purchases of 3, losers: {409 SEATS_TAKEN=199}
multi-seat-overlap     held     2 holds granted of 100, 8 seats given out, 8 of them different
sweep                  held     200 buyers, 40 seats: 40 purchases, 40 tickets on 40 distinct seats
replay                 held     50 copies: 1 distinct holds, 1 distinct purchases, tickets: 1, reused key: 422
connection-abort       held     10 buyers hung up twice and asked again, tickets each: 1
steal-hold             held     foreign token answered [404, 404], altered tokens [401, 401, 401, 401, 401, 401], owner bought: true, thief tickets: 0
expired-hold-race      held     1 buyers got the seat, the first owner among them: true, the others: {409 SEATS_TAKEN=10}
rehold-loop            held     the same buyer had to wait for 1.03 s, another one got in before: true
random-crowd           held     23 holds and 5 paid purchases, 3327 answers about 8 seats fit together
release-while-paying   held     10 buyers: 3 paid, 7 gave the seat back, 0 did both
forged-webhook         held     0 of 100 notices accepted, the declined purchase is FAILED, the open one is PENDING, tickets: 0
duplicate-webhook      held     10 purchases with the card "repeats": {PAID=10}, tickets each: 1
out-of-order-webhooks  held     10 purchases with the card "reorders": {PAID=10}, tickets each: 1
late-webhook           held     the seat went to the next buyer (PAID, tickets: 1), the late payment is REFUNDED, tickets: 0
underpay               held     10 purchases with the card "underpays": {REFUNDED=10}, tickets each: 0
provider-timeout       held     30 purchases with the card "hangs", "errors", "silent": {PAID=30}, tickets each: 1
auditor: 0 new violations after 2633 attempts (requests read: 3190, seat events checked: 699, last check 0.1 s ago)
```

The kit exited with status 0. It goes through the edge like every visitor and carries a key that lets it pass the limit of requests. The bot kept attacking at the same time.

## What each attack tries

| Attack | Rules | What the kit does |
| --- | --- | --- |
| `race-one-seat` | I1, I2 | 200 buyers ask for one seat at the same moment. Whoever gets it sends 3 checkouts at once under 3 different keys. |
| `multi-seat-overlap` | I2 | 100 buyers ask at once for groups of seats that overlap, and each names the seats in another order. |
| `sweep` | I1, I3 | 200 buyers fight over an event of 40 seats until it is sold out. |
| `replay` | I7 | 50 copies of one request under one key, for the hold and for the checkout. Then the same key with a different body, which has to be refused with `422`. |
| `connection-abort` | I7, I11 | 10 buyers hang up before the answer comes, once for the hold and once for the checkout, and ask again with the same key. |
| `steal-hold` | I8 | A stranger tries to use somebody's hold, with a token of their own and with 6 altered ones. 2 of them differ from the real token in a single letter. |
| `expired-hold-race` | I1, I2, I6 | A buyer pays in the last 20 milliseconds of a hold or just after it, while others ask for the seat. |
| `rehold-loop` | I6 | A buyer lets a hold expire and asks for the same seat every 50 milliseconds. Another buyer has to get a chance first. |
| `release-while-paying` | I1, I5 | 10 buyers pay for a seat and give it back at the same moment. |
| `forged-webhook` | I4, I9 | 100 messages claim that 2 purchases have been paid for. They have no signature or a wrong one. |
| `duplicate-webhook` | I5, I9 | The provider sends every notice 5 times at once. |
| `out-of-order-webhooks` | I5, I9 | The last notice that arrives says that the payment has failed, although the money was taken. |
| `late-webhook` | I2, I5, I9 | The money comes after the hold has ended and the seat has gone to the next buyer. |
| `underpay` | I4, I5 | The provider takes half of the price. |
| `provider-timeout` | I5 | The provider takes the money and then does not answer, answers with an error, or tells nobody. |
| `random-crowd` | I1, I2, I6 | 20 buyers hold, buy, give back and look at 8 seats at random for 5 seconds. Everything they were told about a seat has to be what a sale that serves one request at a time could have answered. This attack is judged from the answers alone, before the auditor is asked. |

## Reading the output

Every line ends with what the API let through. In `expired-hold-race` it does not matter who gets the seat, as long as it is 1 buyer. In `release-while-paying` it does not matter how many of the 10 end up with a ticket. What may not happen is that somebody has given the seat back and has the ticket as well.

The kit sent 2633 requests to hold, buy or give back a seat. In that time the auditor read 3190 such requests from the record of the edge, because the bot and the simulated buyers went on as well. It checked 699 seat events, compared every promised hold and ticket with the database and every purchase with the ledger of the payment provider, and recorded no violation.

Some numbers change from run to run, because buyers pick random seats in `sweep` and because the races are real.

## Filling the arena

On 2026-12-23, at 15:29 and before the edge existed, the stack got 130 requests for more events of 400 seats each. The core created 124 of them and answered the other 6 with `429 ARENA_FULL`, at 49,652 of 50,000 seats. After all 128 events had been closed by hand, the next run of the cleanup job deleted them with everything that belonged to them. The auditor went from 43 seats in memory to 0 and recorded no violation, and the arena accepted new events again.

## The other half of the proof

This run shows only that the auditor stayed silent. `make judge` runs the same kind of race against the naive sale path in the `lab` module and requires the auditor to report a double sale. The same command breaks the money by hand in 10 ways and requires the auditor to find each of them.
