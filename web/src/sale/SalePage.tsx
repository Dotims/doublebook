import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import {
  ApiError,
  checkout,
  currentHold,
  type Hold,
  holdSeats,
  isUndecided,
  knownVisitor,
  layout,
  type Purchase,
  purchase,
  release,
  type Sale,
  sales,
  type Ticket,
  tickets,
} from "../lib/api";
import { count, plural } from "../lib/format";
import { Hall, type Section } from "./hall";
import { seatName, seatNames } from "./names";
import { Basket, Finder, Held, MOST_SEATS, Stage, type Step } from "./Panel";
import { Payment } from "./Payment";
import { type Card, isOpen, watch } from "./purchase";
import { SeatIcon } from "./SeatIcon";
import { SeatMap } from "./SeatMap";
import { type Counts, follow, Seats } from "./seats";
import { Tickets } from "./Tickets";

const HOLD = "doublebook.hold";
/** The button that closes a section lies over the map, and so do the numbers below it. */
const CLOSE_HEIGHT = 64;
const NUMBERS_HEIGHT = 36;
/** On a wide screen the name of the concert stands in the corner above the ring. */
const NAME_HEIGHT = 92;

const SILENCE = "The sale does not answer. Asking again.";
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

  if (loaded === null) return <section className="sale" aria-busy="true" />;
  if (typeof loaded === "object") return <OpenSale {...loaded} />;
  return (
    <section className="wrap sale-off">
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

const heldStep = (hold: Hold): Step => ({ name: "held", hold, deadline: deadlineOf(hold) });

/** The seats that nobody else can have because of this step. */
function seatsOf(step: Step): number[] | null {
  if (step.name === "held") return step.hold.seats;
  if (step.name !== "paying") return null;
  return step.purchase === null || isOpen(step.purchase) ? step.hold.seats : null;
}

function messageOf(e: unknown): string {
  if (!(e instanceof ApiError) || isUndecided(e)) return "The sale did not answer. Try again.";
  const wait = e.details.retryAfterSeconds;
  if (e.code !== "COOLDOWN" || typeof wait !== "number") return `${e.message}.`;
  return `Your last hold on these seats ran out, so others go first for ${plural(wait, "second")}.`;
}

function OpenSale({ sale, hall, sections, seats }: Loaded) {
  const [step, setStep] = useState<Step>(CHOOSING);
  const [chosen, setChosen] = useState(NONE);
  const [bought, setBought] = useState<Ticket[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [mapOpen, setMapOpen] = useState(false);
  const [shown, setShown] = useState<{ seat: number } | null>(null);
  const counts = useSyncExternalStore(seats.onStatus, seats.getCounts);
  const live = useSyncExternalStore(seats.onStatus, seats.isLive);
  const wide = useMedia("(min-width: 64rem) and (pointer: fine)");
  const roomy = useMedia("(min-width: 72.01rem)");
  const [panel, setPanel] = useState({ side: 0, height: 0 });
  /** A request for seats whose answer never came. */
  const undecided = useRef<{ seats: string; key: string } | null>(null);

  const held = seatsOf(step);
  const own = useMemo(
    () => new Set([...(held ?? []), ...bought.map((ticket) => ticket.seatNo)]),
    [held, bought],
  );
  const covered = useMemo(() => {
    if (!mapOpen) return { top: wide ? NAME_HEIGHT : 0, right: 0, bottom: 0 };
    return wide
      ? { top: CLOSE_HEIGHT + (roomy ? 0 : NUMBERS_HEIGHT), right: panel.side, bottom: 0 }
      : { top: CLOSE_HEIGHT, right: 0, bottom: panel.height };
  }, [wide, roomy, mapOpen, panel]);

  /** Shows the latest state of a purchase. When it is over, the hold is history. */
  const settle = useCallback((hold: Hold, latest: Purchase) => {
    setStep({ name: "paying", hold, purchase: latest });
    if (isOpen(latest)) return;
    sessionStorage.removeItem(HOLD);
    setBought((before) => [
      ...before.filter((old) => !latest.tickets.some((t) => t.ticketId === old.ticketId)),
      ...latest.tickets,
    ]);
  }, []);

  /** Goes on where this visitor was, for example after the page was loaded again. */
  const resume = useCallback(
    async (holdId: string) => {
      const hold = await currentHold(holdId);
      if (hold.eventId !== sale.id) return;
      if (hold.purchaseId) settle(hold, await purchase(hold.purchaseId));
      else if (hold.status === "ACTIVE") setStep(heldStep(hold));
    },
    [sale.id, settle],
  );

  useEffect(() => {
    if (!knownVisitor()) return;
    tickets()
      .then((all) => setBought(all.filter((ticket) => ticket.eventId === sale.id)))
      .catch(() => {});
    const unfinished = sessionStorage.getItem(HOLD);
    if (!unfinished) return;
    resume(unfinished).catch((e) => {
      if (e instanceof ApiError && e.status === 404) sessionStorage.removeItem(HOLD);
    });
  }, [sale.id, resume]);

  const watched = step.name === "paying" && step.purchase ? step.purchase.purchaseId : null;
  const paidHold = step.name === "paying" ? step.hold : null;
  useEffect(() => {
    if (!watched || !paidHold) return;
    const abort = new AbortController();
    const look = () => purchase(watched, abort.signal);
    (async () => {
      for await (const latest of watch(look, abort.signal)) settle(paidHold, latest);
    })();
    return () => abort.abort();
  }, [watched, paidHold, settle]);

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
    if (step.name === "paying" && !held) setStep(CHOOSING);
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
    const wanted = [...chosen].sort((a, b) => a - b);
    // The same seats after a silence are the same request, or the first one would be in the way.
    if (undecided.current?.seats !== String(wanted)) {
      undecided.current = { seats: String(wanted), key: crypto.randomUUID() };
    }
    try {
      const { key } = undecided.current;
      const made = await holdSeats(sale.id, wanted, key, () => setNotice(SILENCE));
      undecided.current = null;
      sessionStorage.setItem(HOLD, made.holdId);
      setStep(heldStep(made));
      setChosen(NONE);
      setNotice(null);
    } catch (e) {
      if (!isUndecided(e)) undecided.current = null;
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

  const pay = async (current: Extract<Step, { name: "held" }>, card: Card) => {
    setNotice(null);
    setStep({ name: "paying", hold: current.hold, purchase: null });
    let shown = false;
    const show = (first: Purchase) => {
      if (!shown) settle(current.hold, first);
      shown = true;
    };
    // The answer waits for the provider, which may never come. The sale itself may know more.
    const impatient = setTimeout(async () => {
      const id = (await currentHold(current.hold.holdId).catch(() => null))?.purchaseId;
      const early = id && (await purchase(id).catch(() => null));
      if (early) show(early);
    }, 500);
    try {
      show(await checkout(current.hold.holdId, card, () => setNotice(SILENCE)));
      setNotice(null);
    } catch (e) {
      if (shown) return;
      const code = e instanceof ApiError ? e.code : null;
      if (code === "HOLD_LOST") {
        over(CHOOSING, "Your time ran out before the payment. The seats are on sale again.");
      } else if (code === "HOLD_CHECKED_OUT") {
        // Paid for in another tab, or the answer got lost on the way.
        await resume(current.hold.holdId).catch(() => setStep(current));
      } else {
        setStep(current);
        setNotice(messageOf(e));
      }
    } finally {
      clearTimeout(impatient);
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
    <section className="sale" data-open={mapOpen} data-step={step.name}>
      <div className="wrap sale-head">
        <div className="sale-name">
          <h1>{sale.name}</h1>
          <p>{live ? "This map is live." : "Connecting to the hall."}</p>
        </div>
        <Legend counts={counts} />
      </div>
      <div className="hall" data-open={mapOpen} data-compact={wide !== mapOpen}>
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
        <Stage name={sale.name} step={step.name + (chosen.size === 0)} onSize={setPanel}>
          {step.name === "paying" && (
            <Payment
              purchase={step.purchase}
              seats={step.hold.seats.length}
              hall={hall}
              onMore={() => setStep(CHOOSING)}
            />
          )}
          {step.name === "held" && (
            <Held
              step={step}
              hall={hall}
              onPay={(card) => pay(step, card)}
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

/** The same queries as in sale.css. A finger needs larger seats, so a tablet gets the phone's map. */
function useMedia(query: string): boolean {
  const list = useMemo(() => matchMedia(query), [query]);
  const subscribe = useCallback(
    (changed: () => void) => {
      list.addEventListener("change", changed);
      return () => list.removeEventListener("change", changed);
    },
    [list],
  );
  return useSyncExternalStore(subscribe, () => list.matches);
}

function Legend({ counts }: { counts: Counts }) {
  const known = counts.free + counts.held + counts.sold > 0;
  return (
    <ul className="legend" data-known={known}>
      <li>
        <SeatIcon state="free" />
        <strong>{count(counts.free)}</strong> free
      </li>
      <li>
        <SeatIcon state="held" />
        <strong>{count(counts.held)}</strong> on hold
      </li>
      <li>
        <SeatIcon state="sold" />
        <strong>{count(counts.sold)}</strong> sold
      </li>
      <li>
        <SeatIcon state="you" />
        yours
      </li>
    </ul>
  );
}
