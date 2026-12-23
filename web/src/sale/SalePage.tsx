import { useCallback, useEffect, useMemo, useState, useSyncExternalStore } from "react";
import {
  ApiError,
  checkout,
  currentHold,
  type Hold,
  holdSeats,
  knownVisitor,
  layout,
  release,
  type Sale,
  sales,
  type Ticket,
  tickets,
} from "../lib/api";
import { count } from "../lib/format";
import { Hall, type Section } from "./hall";
import { seatName, seatNames } from "./names";
import { Basket, Finder, Held, MOST_SEATS, Paid, Stage, type Step } from "./Panel";
import { SeatMap } from "./SeatMap";
import { type Counts, follow, Seats } from "./seats";
import { Tickets } from "./Tickets";

const HOLD = "doublebook.hold";
const PANEL_WIDTH = 380;
/** The button that closes a section lies over the map of a phone. */
const CLOSE_HEIGHT = 64;

const NONE: ReadonlySet<number> = new Set();
const CHOOSING: Step = { name: "choosing" };

interface Loaded {
  sale: Sale;
  hall: Hall;
  sections: Section[];
  seats: Seats;
}

export function SalePage() {
  const [loaded, setLoaded] = useState<Loaded | "closed" | "failed" | null>(null);

  useEffect(() => {
    let stop = () => {};
    let left = false;
    const load = async () => {
      const [sale] = await sales();
      if (!sale) return "closed";
      const sections = await layout(sale.id);
      return { sale, sections, hall: new Hall(sections), seats: new Seats() };
    };
    load()
      .catch(() => "failed" as const)
      .then((result) => {
        if (left) return;
        if (typeof result === "object") stop = follow(result.sale.id, result.seats);
        setLoaded(result);
      });
    return () => {
      left = true;
      stop();
    };
  }, []);

  if (loaded === null) return <section className="wrap sale" aria-busy="true" />;
  if (typeof loaded === "object") return <OpenSale {...loaded} />;
  return (
    <section className="wrap sale">
      <h1>{loaded === "closed" ? "The next sale opens soon" : "The hall did not load"}</h1>
      <p className="lead">
        {loaded === "closed"
          ? "The last concert is over. A new one opens within a minute, so load this page again."
          : "The sale did not answer. Load this page again in a moment."}
      </p>
    </section>
  );
}

const deadlineOf = (hold: Hold) =>
  performance.now() + Date.parse(hold.expiresAt) - Date.parse(hold.serverTime);

const heldStep = (hold: Hold): Step => ({
  name: "held",
  hold,
  deadline: deadlineOf(hold),
  paying: false,
});

const messageOf = (e: unknown) =>
  e instanceof ApiError ? `${e.message}.` : "The sale did not answer. Try again.";

function OpenSale({ sale, hall, sections, seats }: Loaded) {
  const [step, setStep] = useState<Step>(CHOOSING);
  const [chosen, setChosen] = useState(NONE);
  const [bought, setBought] = useState<Ticket[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [mapOpen, setMapOpen] = useState(false);
  const [shown, setShown] = useState<{ seat: number } | null>(null);
  const counts = useSyncExternalStore(seats.onStatus, seats.getCounts);
  const live = useSyncExternalStore(seats.onStatus, seats.isLive);
  const wide = useSyncExternalStore(onWide, isWide);
  const [panelHeight, setPanelHeight] = useState(0);

  const held = step.name === "held" ? step.hold.seats : null;
  const own = useMemo(
    () => new Set([...(held ?? []), ...bought.map((ticket) => ticket.seatNo)]),
    [held, bought],
  );
  const covered = useMemo(
    () =>
      wide
        ? { top: 0, right: PANEL_WIDTH + 20, bottom: 0 }
        : { top: CLOSE_HEIGHT, right: 0, bottom: panelHeight },
    [wide, panelHeight],
  );

  useEffect(() => {
    if (!knownVisitor()) return;
    tickets()
      .then((all) => setBought(all.filter((ticket) => ticket.eventId === sale.id)))
      .catch(() => {});
    const unfinished = sessionStorage.getItem(HOLD);
    if (!unfinished) return;
    currentHold(unfinished)
      .then((hold) => {
        if (hold.status === "ACTIVE" && hold.eventId === sale.id) setStep(heldStep(hold));
      })
      .catch(() => sessionStorage.removeItem(HOLD));
  }, [sale.id]);

  useEffect(
    () =>
      seats.onChange((changed) => {
        if (step.name !== "choosing") return;
        const lost = changed.filter((seat) => chosen.has(seat) && !seats.isFree(seat));
        if (lost.length === 0) return;
        setChosen(without(chosen, lost));
        setNotice(`${seatNames(hall, lost)} went to somebody else just now.`);
      }),
    [seats, hall, chosen, step.name],
  );

  const toggle = (seat: number) => {
    if (step.name === "paid") setStep(CHOOSING);
    else if (step.name !== "choosing") return;
    setNotice(null);
    if (chosen.has(seat)) setChosen(without(chosen, [seat]));
    else if (own.has(seat)) setNotice(`${seatName(hall, seat)} is already yours.`);
    else if (!seats.isFree(seat)) setNotice(`${seatName(hall, seat)} is taken.`);
    else if (chosen.size === MOST_SEATS) setNotice(`You can take up to ${MOST_SEATS} seats.`);
    else setChosen(new Set([...chosen, seat]));
  };

  const find = (size: number, section: string | null) => {
    const found = hall.together(size, seats.isFree, section);
    setNotice(found ? null : "There is no such gap left. Try fewer seats or another section.");
    if (!found) return;
    setChosen(new Set(found));
    setShown({ seat: found[0] });
  };

  const hold = async () => {
    setNotice(null);
    setStep({ name: "asking" });
    try {
      const made = await holdSeats(sale.id, [...chosen]);
      sessionStorage.setItem(HOLD, made.holdId);
      setStep(heldStep(made));
      setChosen(NONE);
    } catch (e) {
      setStep(CHOOSING);
      const taken = e instanceof ApiError ? e.details.taken : undefined;
      if (Array.isArray(taken)) {
        setChosen(without(chosen, taken));
        setNotice(`${seatNames(hall, taken)} went to somebody else a moment before you asked.`);
      } else {
        setNotice(messageOf(e));
      }
    }
  };

  const over = useCallback((next: Step, text: string | null) => {
    sessionStorage.removeItem(HOLD);
    setStep(next);
    setNotice(text);
  }, []);

  const pay = async (current: Extract<Step, { name: "held" }>) => {
    setNotice(null);
    setStep({ ...current, paying: true });
    try {
      const purchase = await checkout(current.hold.holdId);
      setBought((before) => [...before, ...purchase.tickets]);
      over({ name: "paid", ...purchase }, null);
    } catch (e) {
      if (e instanceof ApiError && e.code === "HOLD_EXPIRED") {
        over(CHOOSING, "Your time ran out before the payment. The seats are on sale again.");
      } else {
        setStep(current);
        setNotice(messageOf(e));
      }
    }
  };

  const letGo = (current: Hold) => {
    over(CHOOSING, null);
    release(current.holdId).catch(() => {});
  };

  const expired = useCallback(
    () => over(CHOOSING, "Your time ran out. The seats are on sale again."),
    [over],
  );

  return (
    <section className="wrap sale">
      <div className="sale-head">
        <h1>{sale.name}</h1>
        <Legend counts={counts} live={live} />
      </div>
      <div
        className="hall"
        data-open={mapOpen}
        style={{ "--panel": `${PANEL_WIDTH}px` } as React.CSSProperties}
      >
        <SeatMap
          hall={hall}
          seats={seats}
          chosen={chosen}
          own={own}
          onToggle={toggle}
          covered={covered}
          open={mapOpen}
          onOpen={setMapOpen}
          shown={shown}
        />
        <Stage step={step.name + (chosen.size === 0)} onHeight={setPanelHeight}>
          {step.name === "paid" && (
            <Paid step={step} hall={hall} onMore={() => setStep(CHOOSING)} />
          )}
          {step.name === "held" && (
            <Held
              step={step}
              hall={hall}
              onPay={() => pay(step)}
              onLetGo={() => letGo(step.hold)}
              onExpired={expired}
            />
          )}
          {(step.name === "choosing" || step.name === "asking") &&
            (chosen.size === 0 && (wide || !mapOpen) ? (
              <Finder sections={sections} open={mapOpen} onFind={find} />
            ) : (
              <Basket
                hall={hall}
                chosen={chosen}
                asking={step.name === "asking"}
                holdSeconds={sale.holdTtlSeconds}
                notice={notice}
                onDrop={toggle}
                onHold={hold}
              />
            ))}
          <p className="notice" role="status">
            {notice}
          </p>
        </Stage>
      </div>
      {bought.length > 0 && <Tickets tickets={bought} hall={hall} saleName={sale.name} />}
    </section>
  );
}

const without = (seats: ReadonlySet<number>, gone: number[]): ReadonlySet<number> =>
  new Set([...seats].filter((seat) => !gone.includes(seat)));

/** The same query as in sale.css. A finger needs larger seats, so a tablet gets the phone's map. */
const wideScreen = matchMedia("(min-width: 64rem) and (pointer: fine)");
const isWide = () => wideScreen.matches;
const onWide = (changed: () => void) => {
  wideScreen.addEventListener("change", changed);
  return () => wideScreen.removeEventListener("change", changed);
};

function Legend({ counts, live }: { counts: Counts; live: boolean }) {
  return (
    <div className="legend">
      <ul>
        <li data-state="free">{count(counts.free)} free</li>
        <li data-state="held">{count(counts.held)} being decided</li>
        <li data-state="sold">{count(counts.sold)} sold</li>
        <li data-state="you">yours</li>
      </ul>
      <p className="muted">{live ? "This map is live." : "Connecting to the hall."}</p>
    </div>
  );
}
