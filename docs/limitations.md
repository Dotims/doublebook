# Limitations

- Everything runs on one machine. There is no public instance, no load test and no performance number yet.
- The payment provider is a simulator that was written together with the sale. It misbehaves in the ways somebody thought of.
- While the provider is down nobody can buy, and seats that have been checked out stay blocked until their hold ends, at most 5 minutes after it began.
- An order can reach the provider after the sale has given up on it. The provider's notice repairs that. If the notice is lost as well, the auditor reports the money, and nobody sends it back by itself.
- While the database is away, the core answers 503 and asks for a repeat with the same key. The page repeats by itself up to 7 times and then says that the sale did not answer. A purchase that had begun goes on when the database is back.
- If the network loses the connections to the database without closing them, the sessions that were idle stay on the server until TCP gives up on them. They hold no locks, but they count against the server's limit of connections.
- The fault tests run without the edge, so the checks of what visitors were told have not been tried under faults.
- The auditor starts from the answers that visitors got. If something changed in the database and no recorded request explains it, the auditor does not notice that as long as the result breaks no other rule. It also does not judge refusals.
- A buyer whose hold has expired cannot start a new hold for that event until the cleanup job has marked the old one, which it does every second. Other buyers are not affected and can take the seats from the deadline on.
- One person can open many sessions and hold many seats until the holds expire. The limit per address slows this down without preventing it.
- The live map can be a moment behind the sale. A seat that looks free may be gone, and the buyer then gets a refusal.
- A sale and its tickets are deleted about a day after the sale opens, an event made for attacks after 16 to 42 minutes. If the auditor is down for longer than that, it never sees those events.
- Flyway 12.11 warns that PostgreSQL 19 is newer than the versions it was verified with. The migrations run, and the tests use the same version.

An independent review on 2026-12-23 found no way to sell a seat twice. It did find gaps in the judge and in the attack kit, which are fixed and have tests (incidents 0002 to 0006). One finding is still open:

- The auditor would not notice a seat that changed without an event. It compares the state with the invariants and replays the events, but it does not yet compare the two with each other.
