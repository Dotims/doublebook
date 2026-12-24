import { memo } from "react";
import { type AuditStatus, auditStatus, type BotReport, botReport } from "../lib/api";
import { count, plural } from "../lib/format";
import { usePolled } from "../lib/polled";

const OUTCOMES = {
  HELD: "did not get through",
  BROKEN: "got through",
  UNCLEAR: "no clear result",
};

const TRIES: Record<string, string> = {
  "race-one-seat": "50 buyers ask for one seat at once, and the winner pays 3 times",
  "multi-seat-overlap": "50 buyers ask for groups of 4 seats that overlap",
  sweep: "50 buyers fight over 10 seats until none is left",
  replay: "One request is sent 50 times with the same key, to buy more than once",
  "connection-abort": "Buyers hang up before the answer comes and ask again",
  "steal-hold": "A stranger's token and 6 altered ones try to use somebody's hold",
  "expired-hold-race": "A buyer pays in the last moment of a hold while others ask for the seat",
  "rehold-loop": "A buyer tries to keep a seat by holding it again and again",
  "random-crowd": "10 buyers hold, buy and give back the same 8 seats at random",
  "release-while-paying": "Buyers pay for a seat and give it back in the same moment",
  "forged-webhook": "50 made-up messages say that a payment has gone through",
  "duplicate-webhook": "The payment provider reports every payment 5 times at once",
  "out-of-order-webhooks": "The provider's last message about a good payment says it failed",
  "late-webhook": "The money comes when the seat belongs to somebody else",
  underpay: "The provider takes only half of the price",
  "provider-timeout": "The provider takes the money and does not say so",
};

export const Bot = memo(function Bot() {
  const bot = usePolled<BotReport>(botReport, 5000);
  const audit = usePolled<AuditStatus>(auditStatus, 2000);
  return (
    <section className="wrap bot">
      <h2>The bot never stops</h2>
      <p className="lead">
        The sale is attacked by its own bot around the clock, with 10 seconds between attacks. The
        auditor compares what every buyer was told with the database and every ticket with the books
        of the payment provider, and looks for a seat with 2 owners.
      </p>
      <dl className="totals">
        <div>
          <dt>attacks by the bot since it started</dt>
          <dd className="big">{bot ? count(bot.runs) : "..."}</dd>
        </div>
        <div data-broken={bot && bot.broken > 0 ? "true" : undefined}>
          <dt>of them got through</dt>
          <dd className="big">{bot ? count(bot.broken) : "..."}</dd>
        </div>
        <div>
          <dt>requests for seats so far, by everybody</dt>
          <dd className="big">{audit?.wire ? count(audit.wire.attempts) : "..."}</dd>
        </div>
        <div data-broken={audit && audit.violations > 0 ? "true" : undefined}>
          <dt>broken rules found</dt>
          <dd className="big">{audit ? count(audit.violations) : "..."}</dd>
        </div>
      </dl>
      <p className="muted">
        {audit && freshness(audit)}
        {bot && bot.unclear > 0 && ` ${unanswered(bot.unclear)}`}
      </p>
      {bot && bot.latest.length > 0 && (
        <div>
          <table className="attacks">
            <thead>
              <tr>
                <th scope="col">Attack</th>
                <th scope="col">What it tries</th>
                <th scope="col">Last time</th>
              </tr>
            </thead>
            <tbody>
              {bot.latest.map((attack) => (
                <tr key={attack.name}>
                  <th scope="row">{attack.name}</th>
                  <td>{TRIES[attack.name] ?? attack.observed}</td>
                  <td data-broken={attack.outcome === "BROKEN" ? "true" : undefined}>
                    {OUTCOMES[attack.outcome]}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
});

const unanswered = (attacks: number) =>
  `${plural(attacks, "more attack")} of the bot could not be judged, because the sale did not answer.`;

function freshness(audit: AuditStatus): string {
  if (audit.blind) return "The auditor cannot read the history right now, so it makes no claims.";
  const seconds = Math.max(1, Math.round(audit.secondsSinceLastCheck));
  const missing = audit.wire?.missing ?? 0;
  return [
    `Last check ${plural(seconds, "second")} ago.`,
    `${plural(audit.eventsChecked, "change")} of seats so far.`,
    missing > 0 && `${plural(missing, "request")} left no record and could not be checked.`,
  ]
    .filter(Boolean)
    .join(" ");
}
