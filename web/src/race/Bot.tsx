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
  replay: "One request is sent 20 times with the same key, to buy more than once",
  "steal-hold": "A stranger's token and 6 altered ones try to use somebody's hold",
  sweep: "60 buyers fight over 20 seats until none is left",
};

export function Bot() {
  const bot = usePolled<BotReport>(botReport, 5000);
  const audit = usePolled<AuditStatus>(auditStatus, 2000);
  return (
    <section className="wrap bot">
      <h2>The bot never stops</h2>
      <p className="lead">
        Between visitors the sale is attacked by its own bot, one attack every 10 seconds. The
        auditor compares what every buyer was told with the database and looks for a seat with 2
        owners.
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
}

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
