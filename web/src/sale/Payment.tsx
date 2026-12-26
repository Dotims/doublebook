import { useEffect, useState } from "react";
import type { Purchase } from "../lib/api";
import { money, plural } from "../lib/format";
import type { Hall } from "./hall";
import { isOpen, told, whyRefunded } from "./purchase";

/** A purchase from the moment the money is asked for, whatever becomes of it. */
export function Payment(props: {
  /** Null while the first answer is on its way. */
  purchase: Purchase | null;
  seats: number;
  hall: Hall;
  onMore: () => void;
}) {
  const { purchase, hall, onMore } = props;
  const over = purchase !== null && !isOpen(purchase);
  return (
    <div className="payment">
      <div role="status">
        <Outcome purchase={purchase} seats={props.seats} />
      </div>
      {purchase && purchase.tickets.length > 0 && (
        <div className="roll">
          <ul>
            {purchase.tickets.map((ticket) => {
              const { section, row, col } = hall.place(ticket.seatNo);
              return (
                <li key={ticket.ticketId} className="stub">
                  <b className="big">{section.name}</b> row <b className="big">{row}</b> seat{" "}
                  <b className="big">{col}</b>
                </li>
              );
            })}
          </ul>
        </div>
      )}
      <Money purchase={purchase} waiting={!over} />
      {over && (
        <button type="button" className="button quiet" onClick={onMore}>
          {purchase.status === "PAID" ? "Buy more seats" : "Choose seats again"}
        </button>
      )}
    </div>
  );
}

function Outcome({ purchase, seats }: { purchase: Purchase | null; seats: number }) {
  switch (purchase?.status) {
    case "PAID":
      return (
        <p>
          <strong className="outcome big">Paid {money(purchase.amountCents)}.</strong>{" "}
          {seats === 1 ? "This seat is yours." : "These seats are yours."}
        </p>
      );
    case "FAILED":
      return (
        <p>
          <strong className="outcome big">The payment did not go through.</strong> Nothing was
          charged, and the {seats === 1 ? "seat is" : "seats are"} on sale again.
        </p>
      );
    case "REFUND_PENDING":
      return (
        <p>
          <strong className="outcome big">Your money is going back.</strong> {whyRefunded(purchase)}
        </p>
      );
    case "REFUNDED":
      return (
        <p>
          <strong className="outcome big">Your money went back.</strong> {whyRefunded(purchase)}
        </p>
      );
    default:
      return (
        <p>
          <strong className="outcome big">
            {purchase ? `Paying ${money(purchase.amountCents)}` : "Paying"}.
          </strong>{" "}
          Your {plural(seats, "seat")} {seats === 1 ? "stays" : "stay"} yours while the money is on
          its way.
        </p>
      );
  }
}

/** What the sale and the provider told each other, with the time since the first request. */
function Money({ purchase, waiting }: { purchase: Purchase | null; waiting: boolean }) {
  const [opened] = useState(() => performance.now());
  const [now, setNow] = useState(opened);
  useEffect(() => {
    if (!waiting) return;
    const timer = setInterval(() => setNow(performance.now()), 100);
    return () => clearInterval(timer);
  }, [waiting]);
  const steps = purchase?.history ?? [];
  const start = steps.length > 0 ? Date.parse(steps[0].at) : 0;
  const asked = Math.max(1, ...steps.map((step) => step.request ?? 1));
  return (
    <ol className="money" aria-label="What happened to the money">
      {steps.map((step) => (
        <li key={step.what + step.at} className="money-step">
          <span className="money-at">{after(Date.parse(step.at) - start)}</span>
          {told(step, purchase?.amountCents ?? 0, asked)}
        </li>
      ))}
      {waiting && (
        <li className="money-step" data-waiting="true">
          <span className="money-at" aria-hidden="true">
            {seconds(now - opened)}
          </span>
          Waiting for the provider
        </li>
      )}
    </ol>
  );
}

const seconds = (ms: number) => `${(ms / 1000).toFixed(1)} s`;
const after = (ms: number) => (ms < 1000 ? `${ms} ms` : seconds(ms));
