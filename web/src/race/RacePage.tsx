import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import type { Crowd } from "../crowd/Crowd";
import { ApiError, lastRace, type RaceStep, race } from "../lib/api";
import { count, millis, plural } from "../lib/format";
import { AllRequests } from "./AllRequests";
import { Arena } from "./Arena";
import { Bot } from "./Bot";
import { Ended } from "./Ended";
import { type Lane, lastAnswer, type Shot, toLanes } from "./model";
import { msInOneSecond, slowdown, useReplay } from "./replay";
import { Yourself } from "./Yourself";

type Of<T extends RaceStep["type"]> = Extract<RaceStep, { type: T }>["data"];

interface Run {
  buyers: number;
  shots: Shot[];
  payments: Of<"checkout">[];
  seat: Of<"seat"> | null;
  verdict: Of<"verdict"> | null;
}

type Stage = "loading" | "empty" | "lining-up" | "racing" | "replay" | "over";

const NO_RUN: Run = { buyers: 0, shots: [], payments: [], seat: null, verdict: null };
const NO_LANES: Lane[] = [];
const FEWEST = 10;
const MOST = 500;

function add(run: Run, step: RaceStep): Run {
  switch (step.type) {
    case "start":
      return { ...NO_RUN, buyers: step.data.buyers };
    case "shot":
      return { ...run, shots: [...run.shots, step.data] };
    case "checkout":
      return { ...run, payments: [...run.payments, step.data] };
    case "seat":
      return { ...run, seat: step.data };
    case "verdict":
      return { ...run, verdict: step.data };
    case "failed":
      return run;
  }
}

export function RacePage() {
  const [buyers, setBuyers] = useState(200);
  const [run, setRun] = useState<Run>(NO_RUN);
  const [stage, setStage] = useState<Stage>("loading");
  const [own, setOwn] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  /** What the people on the floor stand for. */
  const [written, setWritten] = useState(`${buyers}`);
  const current = useRef<AbortController | null>(null);
  const crowd = useRef<Crowd | null>(null);

  useEffect(() => {
    const visit = new AbortController();
    crowd.current?.stand(["200"], 200);
    lastRace(visit.signal)
      .then((steps) => {
        if (current.current) return;
        setRun(steps.reduce(add, NO_RUN));
        setStage("over");
      })
      .catch(() => setStage((now) => (now === "loading" ? "empty" : now)));
    return () => {
      visit.abort();
      current.current?.abort();
    };
  }, []);

  const complete = run.shots.length > 0 && run.shots.length === run.buyers;
  const lanes = useMemo(() => (complete ? toLanes(run.shots) : NO_LANES), [complete, run.shots]);
  // The last verdict keeps its place while the next race runs, so the page does not jump.
  const results = useRef<{ run: Run; lanes: Lane[] } | null>(null);
  if (stage === "over" && complete) results.current = { run, lanes };
  const finished = useCallback(() => setStage("over"), []);
  const now = useReplay(lanes, stage === "replay", finished);

  const tickets = run.seat?.tickets ?? null;
  useEffect(() => {
    if (stage === "replay") crowd.current?.begin(lanes, msInOneSecond(lanes));
  }, [stage, lanes]);
  useEffect(() => crowd.current?.clock(now), [now]);
  useEffect(() => {
    if (!own || tickets === null || (stage !== "replay" && stage !== "over")) return;
    const words = ending(tickets);
    crowd.current?.end(words);
    setWritten(words.join(" "));
  }, [own, stage, tickets]);

  const write = (people: number, eager = false) => {
    setWritten(`${people}`);
    crowd.current?.stand([`${people}`], people, eager);
  };

  const start = async () => {
    const abort = new AbortController();
    current.current = abort;
    setProblem(null);
    setOwn(true);
    setRun({ ...NO_RUN, buyers });
    setStage("lining-up");
    write(buyers, true);
    let latest: Run = { ...NO_RUN, buyers };
    try {
      for await (const step of race(buyers, abort.signal)) {
        if (step.type === "failed") throw new ApiError(0, "FAILED", step.data.reason);
        latest = add(latest, step);
        // Drawing starts when the last answer is in: only then the order is known.
        if (step.type === "start") setStage("racing");
        if (step.type !== "shot") setRun(latest);
        else if (latest.shots.length === latest.buyers) {
          setRun(latest);
          setStage("replay");
        }
      }
    } catch (e) {
      if (abort.signal.aborted) return;
      setProblem(e instanceof ApiError ? `${e.message}.` : "The race broke off.");
      setOwn(false);
      setRun(results.current?.run ?? NO_RUN);
      setStage(results.current ? "over" : "empty");
      write(buyers);
    }
  };

  const busy = stage === "lining-up" || stage === "racing" || stage === "replay";
  const known = stage !== "loading" && stage !== "empty";

  return (
    <>
      <section className="opening">
        <h1>Try to sell one seat twice</h1>
        <p className="lead">
          Everybody below is one request to a concert sale that is open to attack. They all want the
          same chair.
        </p>
        <Arena
          crowd={crowd}
          label={`People seen from above stand in the shape of the words ${written}, next to one chair`}
        />
        <Controls
          buyers={buyers}
          onChange={(people) => {
            setBuyers(people);
            write(people);
          }}
          busy={busy}
          onStart={start}
        />
        <p role="status">{problem ?? statusText(stage, own, run.buyers, lanes)}</p>
      </section>
      {known && (
        <section className="wrap race">
          <h2>Where they all ended up</h2>
          <Ended
            lanes={lanes}
            before={results.current?.lanes ?? NO_LANES}
            now={now}
            payments={stage === "over" ? run.payments : null}
          />
          {results.current && (
            <div className="results" data-ready={stage === "over"}>
              <Ruling run={results.current.run} />
              <AllRequests lanes={results.current.lanes} />
            </div>
          )}
        </section>
      )}
      <Bot />
      <Yourself />
    </>
  );
}

function statusText(stage: Stage, own: boolean, buyers: number, lanes: Lane[]): string {
  const duration = lastAnswer(lanes);
  switch (stage) {
    case "loading":
      return "";
    case "empty":
      return "Nobody has raced yet.";
    case "lining-up":
      return `${count(buyers)} buyers are lining up.`;
    case "racing":
      return `${count(buyers)} buyers ask for the same seat.`;
    case "replay":
      return `Replay, ${slowdown(lanes).toFixed(1)} times slower than it happened.`;
    case "over":
      return own
        ? `Your race: ${count(buyers)} buyers, one seat, ${millis(duration)}.`
        : `The latest race: ${count(buyers)} buyers, one seat, ${millis(duration)}.`;
  }
}

function Controls(props: {
  buyers: number;
  onChange: (buyers: number) => void;
  busy: boolean;
  onStart: () => void;
}) {
  const id = useId();
  const { buyers, busy } = props;
  const at = `${((buyers - FEWEST) / (MOST - FEWEST)) * 100}%`;
  return (
    <div className="send">
      <button type="button" className="button" disabled={busy} onClick={props.onStart}>
        Send {count(buyers)} buyers
      </button>
      <div className="how-many">
        <label htmlFor={id}>How many at once</label>
        <input
          id={id}
          type="range"
          min={FEWEST}
          max={MOST}
          step={10}
          value={buyers}
          disabled={busy}
          style={{ "--at": at } as React.CSSProperties}
          onChange={(event) => props.onChange(event.target.valueAsNumber)}
        />
      </div>
    </div>
  );
}

function Ruling({ run }: { run: Run }) {
  if (!run.verdict) {
    return (
      <div className="ruling">
        <strong>{sold(run.seat?.tickets ?? null)}</strong>
        <p className="muted">The auditor is still checking.</p>
      </div>
    );
  }
  const { obstacle, newViolations, eventsChecked, requestsRead, secondsAfterTheRace } = run.verdict;
  if (obstacle) {
    return (
      <div className="ruling">
        <strong>No verdict.</strong>
        <p>The auditor says {obstacle}.</p>
      </div>
    );
  }
  if (newViolations > 0) {
    return (
      <div className="ruling" data-broken="true">
        <strong>The auditor found {plural(newViolations, "violation")}.</strong>
        <p>The evidence is frozen and a report is being written.</p>
      </div>
    );
  }
  return (
    <div className="ruling">
      <strong>{sold(run.seat?.tickets ?? null)}</strong>
      <p>
        The auditor is a separate program with its own copy of the rules. Within{" "}
        {secondsAfterTheRace.toFixed(1)} s it read {plural(requestsRead, "answer")} and{" "}
        {plural(eventsChecked, "change")} of seats and found nothing wrong.
      </p>
    </div>
  );
}

/** From the tickets that the buyers can show, because an auditor is also happy without a sale. */
function sold(tickets: number | null): string {
  if (tickets === null) return "Not sold twice.";
  if (tickets === 0) return "Not sold.";
  return tickets === 1 ? "Sold once." : `Sold ${plural(tickets, "time")}.`;
}

/** The same in the letters that a crowd can stand in. */
function ending(tickets: number): string[] {
  if (tickets === 0) return ["NOT", "SOLD"];
  return ["SOLD", tickets === 1 ? "ONCE" : tickets === 2 ? "TWICE" : `${tickets} TIMES`];
}
