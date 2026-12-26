import {
  type KeyboardEvent,
  type PointerEvent,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { columns, depthOf, sizeFor } from "../crowd/columns";
import { Lineup } from "../crowd/Lineup";
import type { RaceStep } from "../lib/api";
import { count, millis, plural } from "../lib/format";
import { onThemeChange } from "../lib/theme";
import {
  answeredBy,
  type Lane,
  longestLine,
  type Outcome,
  seatGoneAt,
  tally,
  ticks,
  verdictOf,
} from "./model";
import { widthInMs } from "./replay";

type Payment = Extract<RaceStep, { type: "checkout" }>["data"];

const OUTCOMES: Outcome[] = ["won", "waited", "late", "failed"];
const PX_PER_TICK = 96;
/** Half of the widest label on the scale. */
const HALF_TICK = 32;
/** Half of the shoulders in px, and the longest column. */
const PEOPLE = { least: 3, most: 10 };
const LONGEST = 250;
/** The winner sits in a pool of light below a line of text. Both in px. */
const POOL = 100;
const LABEL = 34;

const KEYS: Record<string, number> = {
  ArrowDown: 1,
  ArrowRight: 1,
  ArrowUp: -1,
  ArrowLeft: -1,
  PageDown: 10,
  PageUp: -10,
  Home: Number.NEGATIVE_INFINITY,
  End: Number.POSITIVE_INFINITY,
};

interface Props {
  lanes: Lane[];
  /** Keeps the room on the page while the next race runs. */
  before: Lane[];
  /** What has happened by then is shown. */
  now: number;
  /** Null until the race is over. */
  payments: Payment[] | null;
}

/** Everybody stands at the moment of their answer, in one group for each way it could end. */
export function Ended({ lanes, before, now, payments }: Props) {
  const strip = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const lineup = useRef<Lineup | null>(null);
  const drawn = useRef<Lane[] | null>(null);
  const [strips, setStrips] = useState({ width: 0, height: 0 });
  const [marked, setMarked] = useState<number | null>(null);

  const all = lanes.length > 0 ? lanes : before;
  const duration = widthInMs(all);
  const { width } = strips;
  const x = (ms: number) => (ms / duration) * width;
  const groups = useMemo(() => plan(all, width), [all, width]);

  useEffect(() => {
    const [element, area] = [canvas.current, strip.current];
    if (!element || !area) return;
    const people = new Lineup(element);
    lineup.current = people;
    drawn.current = null;
    const resized = new ResizeObserver(([{ contentRect }]) =>
      setStrips({ width: contentRect.width, height: contentRect.height }),
    );
    resized.observe(area);
    const seen = new IntersectionObserver(([entry]) => people.show(entry.isIntersecting), {
      rootMargin: "0px 0px -18% 0px",
    });
    seen.observe(area);
    const stopTheme = onThemeChange(() => people.repaint());
    return () => {
      stopTheme();
      seen.disconnect();
      resized.disconnect();
      people.stop();
    };
  }, []);

  useLayoutEffect(() => {
    const area = strip.current?.getBoundingClientRect();
    if (!area || !list.current || strips.width === 0) return;
    const rows = [...list.current.querySelectorAll(".room")].map((room) => {
      const box = room.getBoundingClientRect();
      return { x: box.x - area.x, y: box.y - area.y, width: box.width, height: box.height };
    });
    const guests = lanes.map((lane) => {
      const row = groups.rows.findIndex(({ outcome }) => outcome === lane.outcome);
      const spot = groups.spots.get(lane) ?? { x: 0, y: 0 };
      const won = lane.outcome === "won";
      const floor = rows[row].y + rows[row].height;
      const y = won ? (rows[row].y + LABEL + floor) / 2 : floor + spot.y;
      return { x: spot.x, y, at: lane.end, row, won };
    });
    lineup.current?.layout(
      { width: area.width, height: area.height, rows, guests, size: groups.size },
      drawn.current === lanes,
    );
    drawn.current = lanes;
    setMarked(null);
  }, [lanes, groups, strips]);

  useEffect(() => lineup.current?.clock(now), [now]);
  useEffect(() => lineup.current?.mark(marked), [marked]);

  const last = lanes.length - 1;
  const pointAt = (event: PointerEvent) => {
    if (last < 0 || now < duration) return;
    const box = event.currentTarget.getBoundingClientRect();
    const spot = { x: event.clientX - box.left, y: event.clientY - box.top };
    setMarked(lineup.current?.at(spot) ?? null);
  };
  const pointWithKeys = (event: KeyboardEvent) => {
    const step = KEYS[event.key];
    if (step === undefined || last < 0) return;
    event.preventDefault();
    setMarked((lane) => Math.min(last, Math.max(0, (lane ?? -Math.sign(step)) + step)));
  };

  const gone = seatGoneAt(lanes);
  const winner = lanes.findIndex((lane) => lane.outcome === "won");
  const read = lanes[marked ?? Math.max(0, winner)];
  const answered = tally(answeredBy(lanes, now));

  const goneAt = `${((gone ?? 0) / duration) * 100}%`;

  return (
    <div
      className="ended"
      data-gone={gone !== null && now >= gone}
      style={{ "--gone": goneAt } as React.CSSProperties}
    >
      <ul className="groups" ref={list}>
        {groups.rows.map(({ outcome, room }) => (
          <li className="group" key={outcome} data-outcome={outcome}>
            <span className="big">{count(answered[outcome])}</span>
            <p>
              <strong>{TITLES[outcome]}</strong>
              <span className="muted">{about(outcome, lanes, payments)}</span>
            </p>
            <div className="room" style={{ minHeight: room }}>
              {outcome === "won" && gone !== null && (
                <span className="gone" data-side={x(gone) + 220 > width ? "left" : "right"}>
                  seat gone after {millis(gone)}
                </span>
              )}
            </div>
          </li>
        ))}
      </ul>
      <div
        ref={strip}
        className="strip"
        role="slider"
        tabIndex={read ? 0 : -1}
        aria-label={
          read
            ? `${lanes.length} requests for one seat, in the order in which they were served`
            : "The race is on"
        }
        aria-disabled={!read}
        aria-valuemin={1}
        aria-valuemax={Math.max(1, lanes.length)}
        aria-valuenow={read ? lanes.indexOf(read) + 1 : 1}
        aria-valuetext={
          read &&
          `Buyer ${read.shot.buyer + 1} ${verdictOf(read)}, answer after ${millis(read.end - read.start)}`
        }
        onPointerMove={pointAt}
        onPointerDown={pointAt}
        onPointerLeave={() => setMarked(null)}
        onKeyDown={pointWithKeys}
        onBlur={() => setMarked(null)}
      >
        <canvas ref={canvas} />
        {marked !== null && lanes[marked] && (
          <Tip lane={lanes[marked]} at={lineup.current?.standsAt(marked)} width={width} />
        )}
      </div>
      <div className="strip-axis" aria-hidden="true">
        {width > 0 &&
          all.length > 0 &&
          ticks(duration, Math.max(2, Math.floor(width / PX_PER_TICK))).map((tick) => (
            <span
              key={tick}
              data-at={tick === 0 ? "start" : x(tick) + HALF_TICK > width ? "end" : undefined}
              style={{ left: x(tick) }}
            >
              {tick === 0 ? "start" : millis(tick)}
            </span>
          ))}
      </div>
    </div>
  );
}

/** Where the people of every group stand, from the left end of the floor and from its lower edge. */
function plan(lanes: Lane[], width: number) {
  const duration = widthInMs(lanes);
  const present = OUTCOMES.filter(
    (outcome) => outcome !== "failed" || lanes.some((lane) => lane.outcome === outcome),
  );
  const members = present.map((outcome) => lanes.filter((lane) => lane.outcome === outcome));
  const places = members.map((group) => group.map((lane) => lane.end / duration));
  const size = width > 0 ? sizeFor(places, width, LONGEST, PEOPLE) : PEOPLE.least;
  const spots = new Map<Lane, { x: number; y: number }>();
  const rows = present.map((outcome, i) => {
    const row = columns(places[i], width, size);
    members[i].forEach((lane, k) => {
      spots.set(lane, row[k]);
    });
    const room = outcome === "won" ? POOL + LABEL : depthOf(row, size) + size;
    return { outcome, room: Math.max(3 * size, room) };
  });
  return { size, spots, rows };
}

function Tip(props: { lane: Lane; at: { x: number; y: number } | undefined; width: number }) {
  const { lane, at, width } = props;
  if (!at) return null;
  const { look, lock } = lane.shot.phases;
  return (
    <div
      className="tip"
      data-side={at.x + 300 > width ? "left" : "right"}
      style={{ left: at.x, top: at.y }}
    >
      <strong>
        Buyer {lane.shot.buyer + 1} {verdictOf(lane)}
      </strong>
      <dl>
        <dt>On the way to the sale</dt>
        <dd>{millis(lane.core - lane.start)}</dd>
        {look !== undefined && (
          <>
            <dt>Looking at the seat</dt>
            <dd>{millis(look)}</dd>
          </>
        )}
        {lock !== undefined && (
          <>
            <dt>In line for the seat</dt>
            <dd>{millis(lock)}</dd>
          </>
        )}
        <dt>On the way back</dt>
        <dd>{millis(lane.end - lane.done)}</dd>
      </dl>
    </div>
  );
}

const TITLES: Record<Outcome, string> = {
  won: "got the seat",
  waited: "stood in line and lost",
  late: "found it taken",
  failed: "got no clear answer",
};

function about(outcome: Outcome, lanes: Lane[], payments: Payment[] | null): string {
  const some = lanes.some((lane) => lane.outcome === outcome);
  switch (outcome) {
    case "won":
      return aboutTheWinner(lanes, payments);
    case "waited":
      if (payments && !some) return "Nobody had to wait for a turn this time.";
      return `They asked while it was still free and waited${payments ? ` up to ${millis(longestLine(lanes))}` : ""} for their turn.`;
    case "late":
      if (payments && !some) return "Nobody came after the seat was gone.";
      return "They got a no after one look, without waiting in line.";
    case "failed":
      return "An error or a broken connection. Asking again with the same key buys nothing twice.";
  }
}

function aboutTheWinner(lanes: Lane[], payments: Payment[] | null): string {
  const winner = lanes.find((lane) => lane.outcome === "won");
  if (!winner) {
    return payments
      ? "Nobody was served. That is a fault, but not a double sale."
      : "Only the first in line can get it.";
  }
  const first = `Buyer ${winner.shot.buyer + 1} was first in line.`;
  if (!payments) return first;
  const paid = payments.filter((payment) => payment.status === 201).length;
  return `${first} They tried to pay ${plural(payments.length, "time")} at once and were charged ${paid === 1 ? "once" : plural(paid, "time")}.`;
}
