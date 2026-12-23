import { type ReactNode, useEffect, useRef, useState } from "react";
import type { Hold, Ticket } from "../lib/api";
import { money, plural } from "../lib/format";
import type { Hall, Section } from "./hall";
import { seatName, seatNames } from "./names";

export const MOST_SEATS = 4;

/** What the visitor is doing. A deadline is on this browser's own clock, not the server's. */
export type Step =
  | { name: "choosing" }
  | { name: "asking" }
  | { name: "held"; hold: Hold; deadline: number; paying: boolean }
  | { name: "paid"; tickets: Ticket[]; amountCents: number };

/** The stage of the hall, where the purchase takes place. */
export function Stage(props: {
  step: string;
  onHeight: (height: number) => void;
  children: ReactNode;
}) {
  const { step, onHeight, children } = props;
  const panel = useRef<HTMLElement>(null);
  useEffect(() => {
    if (!panel.current) return;
    const measure = new ResizeObserver(([entry]) => onHeight(entry.borderBoxSize[0].blockSize));
    measure.observe(panel.current);
    return () => measure.disconnect();
  }, [onHeight]);
  // The button that was pressed is gone with its step. The focus stays in the panel.
  const shown = useRef(step);
  useEffect(() => {
    if (shown.current === step) return;
    shown.current = step;
    if (document.activeElement === document.body) panel.current?.focus({ preventScroll: true });
  }, [step]);
  return (
    <section className="stage" ref={panel} tabIndex={-1} aria-label="Your seats">
      <p className="stage-name">Stage</p>
      {children}
    </section>
  );
}

export function Finder(props: {
  sections: Section[];
  /** A section is open, so seats can be chosen by hand. */
  open: boolean;
  onFind: (count: number, section: string | null) => void;
}) {
  const [size, setSize] = useState(2);
  const [section, setSection] = useState("");
  return (
    <form
      className="finder"
      onSubmit={(event) => {
        event.preventDefault();
        props.onFind(size, section || null);
      }}
    >
      <p>
        {props.open
          ? `Choose up to ${MOST_SEATS} free seats on the map.`
          : "Open a section and choose seats yourself, or say what you need:"}
      </p>
      <div className="finder-row">
        <label>
          Seats together
          <select value={size} onChange={(event) => setSize(Number(event.target.value))}>
            {Array.from({ length: MOST_SEATS }, (_, i) => i + 1).map((n) => (
              <option key={n}>{n}</option>
            ))}
          </select>
        </label>
        <label>
          Section
          <select value={section} onChange={(event) => setSection(event.target.value)}>
            <option value="">Best free</option>
            {props.sections.map((s) => (
              <option key={s.name} value={s.name}>
                {s.name}, {money(s.priceCents)}
              </option>
            ))}
          </select>
        </label>
      </div>
      <button type="submit" className="button">
        Find {plural(size, "seat")}
      </button>
    </form>
  );
}

export function Basket(props: {
  hall: Hall;
  chosen: ReadonlySet<number>;
  asking: boolean;
  holdSeconds: number;
  /** Says something more urgent than how long a hold lasts. */
  notice: string | null;
  onDrop: (seat: number) => void;
  onHold: () => void;
}) {
  const { hall, chosen } = props;
  const minutes = plural(Math.round(props.holdSeconds / 60), "minute");
  const total = [...chosen].reduce((sum, n) => sum + hall.place(n).section.priceCents, 0);
  return (
    <div className="basket">
      {chosen.size === 0 && <p>Choose up to {MOST_SEATS} free seats on the map.</p>}
      <ul>
        {[...chosen]
          .sort((a, b) => a - b)
          .map((seat) => (
            <li key={seat}>
              <span>{seatName(hall, seat)}</span>
              <span className="price">{money(hall.place(seat).section.priceCents)}</span>
              <button
                type="button"
                className="drop"
                disabled={props.asking}
                onClick={() => props.onDrop(seat)}
                aria-label={`Remove ${seatName(hall, seat)}`}
              >
                <svg viewBox="0 0 16 16" aria-hidden="true">
                  <path d="M4 4l8 8M12 4l-8 8" stroke="currentColor" strokeWidth="1.8" />
                </svg>
              </button>
            </li>
          ))}
      </ul>
      <button
        type="button"
        className="button"
        disabled={props.asking || chosen.size === 0}
        onClick={props.onHold}
      >
        {props.asking
          ? "Asking for the seats"
          : `Hold ${chosen.size === 0 ? "seats" : plural(chosen.size, "seat")}`}
      </button>
      {!props.notice && (
        <p className="muted">
          {chosen.size === 0
            ? `Then you have ${minutes} to decide.`
            : `${money(total)} in total, kept for you for ${minutes}.`}
        </p>
      )}
    </div>
  );
}

export function Held(props: {
  step: Extract<Step, { name: "held" }>;
  hall: Hall;
  onPay: () => void;
  onLetGo: () => void;
  onExpired: () => void;
}) {
  const { hold, deadline, paying } = props.step;
  const [since] = useState(() => performance.now());
  const total = hold.seats.reduce((sum, n) => sum + props.hall.place(n).section.priceCents, 0);
  const pay = () => {
    // The second half of a double click on "Hold" must not buy anything.
    if (performance.now() - since > 500) props.onPay();
  };
  return (
    <div className="held">
      <Countdown deadline={deadline} onEnd={paying ? undefined : props.onExpired} />
      <p>{seatNames(props.hall, hold.seats)}</p>
      <div className="held-buttons">
        <button type="button" className="button" disabled={paying} onClick={pay}>
          {paying ? "Paying" : `Pay ${money(total)}`}
        </button>
        <button type="button" className="button quiet" disabled={paying} onClick={props.onLetGo}>
          Let {hold.seats.length === 1 ? "it" : "them"} go
        </button>
      </div>
    </div>
  );
}

function Countdown({ deadline, onEnd }: { deadline: number; onEnd?: () => void }) {
  const [left, setLeft] = useState(() => deadline - performance.now());
  const [total] = useState(() => Math.max(1, deadline - performance.now()));
  useEffect(() => {
    const timer = setInterval(() => setLeft(deadline - performance.now()), 250);
    return () => clearInterval(timer);
  }, [deadline]);
  const ended = left <= 0;
  useEffect(() => {
    if (ended) onEnd?.();
  }, [ended, onEnd]);
  const seconds = Math.max(0, Math.ceil(left / 1000));
  return (
    <div className="countdown" data-short={seconds <= 20}>
      <p role="timer" aria-label={`${plural(seconds, "second")} left to pay`}>
        <span className="big">
          {Math.floor(seconds / 60)}:{String(seconds % 60).padStart(2, "0")}
        </span>{" "}
        to pay
      </p>
      <div className="countdown-bar" aria-hidden="true">
        <div style={{ transform: `scaleX(${Math.max(0, Math.min(1, left / total))})` }} />
      </div>
    </div>
  );
}

export function Paid(props: {
  step: Extract<Step, { name: "paid" }>;
  hall: Hall;
  onMore: () => void;
}) {
  const { tickets, amountCents } = props.step;
  return (
    <div className="paid">
      <p>
        <strong>Paid {money(amountCents)}.</strong>{" "}
        {tickets.length === 1 ? "This seat is yours." : "These seats are yours."}
      </p>
      <ul>
        {tickets.map((ticket) => {
          const { section, row, col } = props.hall.place(ticket.seatNo);
          return (
            <li key={ticket.ticketId} className="stub">
              <span className="big">{section.name}</span> row {row} seat {col}
            </li>
          );
        })}
      </ul>
      <button type="button" className="button quiet" onClick={props.onMore}>
        Buy more seats
      </button>
    </div>
  );
}
