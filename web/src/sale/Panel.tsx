import { type ReactNode, useEffect, useId, useRef, useState } from "react";
import type { Hold, Purchase } from "../lib/api";
import { money, plural } from "../lib/format";
import type { Hall, Section } from "./hall";
import { seatName, seatNames } from "./names";
import { CARDS, type Card } from "./purchase";
import { SeatIcon } from "./SeatIcon";

export const MOST_SEATS = 4;

/** What the visitor is doing. A deadline is on this browser's own clock, not the server's. */
export type Step =
  | { name: "choosing" }
  | { name: "asking" }
  | { name: "held"; hold: Hold; deadline: number }
  | { name: "paying"; hold: Hold; purchase: Purchase | null };

/** The stage of the hall, where the purchase takes place. It moves aside for an open section. */
export function Stage(props: {
  name: string;
  step: string;
  /** How much of the map it covers at the side of a wide screen, and at the bottom of a phone. */
  onSize: (size: { side: number; height: number }) => void;
  children: ReactNode;
}) {
  const { name, step, onSize, children } = props;
  const panel = useRef<HTMLElement>(null);
  const aside = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!panel.current || !aside.current) return;
    const measure = new ResizeObserver(() =>
      onSize({
        side: aside.current?.offsetWidth ?? 0,
        height: panel.current?.offsetHeight ?? 0,
      }),
    );
    measure.observe(panel.current);
    measure.observe(aside.current);
    return () => measure.disconnect();
  }, [onSize]);
  // The button that was pressed is gone with its step. The focus stays in the panel.
  const shown = useRef(step);
  useEffect(() => {
    if (shown.current === step) return;
    shown.current = step;
    if (document.activeElement === document.body) panel.current?.focus({ preventScroll: true });
  }, [step]);
  return (
    <>
      <div className="aside lit" ref={aside} aria-hidden="true">
        <p className="aside-name big">{name}</p>
      </div>
      <section className="stage lit" ref={panel} tabIndex={-1} aria-label="Your seats">
        <p className="stage-name">Stage</p>
        {children}
      </section>
    </>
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
  const group = useId();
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
          ? `Choose up to ${MOST_SEATS} free seats on the map, or find:`
          : "Open a section, or find:"}
      </p>
      <fieldset>
        <legend>Seats together</legend>
        {Array.from({ length: MOST_SEATS }, (_, i) => i + 1).map((n) => (
          <label key={n} className="chair" data-taken={n <= size}>
            <input
              type="radio"
              name={group}
              checked={n === size}
              onChange={() => setSize(n)}
              aria-label={`${n}`}
            />
            <SeatIcon state="free" guest={n} />
          </label>
        ))}
      </fieldset>
      <label className="choice">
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
      {chosen.size === 0 ? (
        <p className="hint">Choose up to {MOST_SEATS} free seats on the map.</p>
      ) : (
        <p className="sum big" key={total}>
          {money(total)}
        </p>
      )}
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
        <p className="kept">
          {chosen.size === 0 ? `Then you have ${minutes} to decide.` : `Kept for ${minutes}.`}
        </p>
      )}
    </div>
  );
}

export function Held(props: {
  step: Extract<Step, { name: "held" }>;
  hall: Hall;
  onPay: (card: Card) => void;
  onLetGo: () => void;
  onExpired: () => void;
}) {
  const { hold, deadline } = props.step;
  const [since] = useState(() => performance.now());
  const [card, setCard] = useState<Card>("ok");
  const total = hold.seats.reduce((sum, n) => sum + props.hall.place(n).section.priceCents, 0);
  const pay = () => {
    // The second half of a double click on "Hold" must not buy anything.
    if (performance.now() - since > 500) props.onPay(card);
  };
  return (
    <div className="held">
      <Countdown deadline={deadline} onEnd={props.onExpired} />
      <p className="held-seats">{seatNames(props.hall, hold.seats)}</p>
      <label className="choice">
        The payment provider
        <select value={card} onChange={(event) => setCard(event.target.value as Card)}>
          {Object.entries(CARDS).map(([name, behaviour]) => (
            <option key={name} value={name}>
              {behaviour}
            </option>
          ))}
        </select>
      </label>
      <div className="held-buttons">
        <button type="button" className="button" onClick={pay}>
          Pay {money(total)}
        </button>
        <button type="button" className="button quiet" onClick={props.onLetGo}>
          Let {hold.seats.length === 1 ? "it" : "them"} go
        </button>
      </div>
      <p className="held-note">
        Nobody is charged. This provider is made up, and it can misbehave.
      </p>
    </div>
  );
}

function Countdown({ deadline, onEnd }: { deadline: number; onEnd: () => void }) {
  const [left, setLeft] = useState(() => deadline - performance.now());
  const [total] = useState(() => Math.max(1, deadline - performance.now()));
  useEffect(() => {
    const timer = setInterval(() => setLeft(deadline - performance.now()), 250);
    return () => clearInterval(timer);
  }, [deadline]);
  const ended = left <= 0;
  useEffect(() => {
    if (ended) onEnd();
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
        <div
          className="countdown-left"
          style={{ transform: `scaleX(${Math.max(0, Math.min(1, left / total))})` }}
        />
      </div>
    </div>
  );
}
