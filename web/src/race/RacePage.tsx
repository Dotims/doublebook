import { useCallback, useEffect, useId, useMemo, useRef, useState } from "react";
import { ApiError, lastRace, type RaceStep, race } from "../lib/api";
import { count, millis, plural } from "../lib/format";
import { AllRequests } from "./AllRequests";
import { Bot } from "./Bot";
import {
  answeredBy,
  type Lane,
  lastAnswer,
  longestLine,
  type Outcome,
  type Shot,
  tally,
  toLanes,
} from "./model";
import { slowdown, useReplay } from "./replay";
import { Strip } from "./Strip";
import { Yourself } from "./Yourself";

type Of<T extends RaceStep["type"]> = Extract<RaceStep, { type: T }>["data"];

interface Run {
  buyers: number;
  shots: Shot[];
  payments: Of<"checkout">[];
  seat: Of<"seat"> | null;
  verdict: Of<"verdict"> | null;
}

type Stage = "empty" | "lining-up" | "racing" | "replay" | "over";

const NO_RUN: Run = { buyers: 0, shots: [], payments: [], seat: null, verdict: null };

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
  const [stage, setStage] = useState<Stage>("empty");
  const [own, setOwn] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const [picked, setPicked] = useState<Outcome | null>(null);
  const current = useRef<AbortController | null>(null);

  useEffect(() => {
    const visit = new AbortController();
    lastRace(visit.signal)
      .then((steps) => {
        if (current.current) return;
        setRun(steps.reduce(add, NO_RUN));
        setStage("over");
      })
      .catch(() => {});
    return () => {
      visit.abort();
      current.current?.abort();
    };
  }, []);

  const complete = run.shots.length > 0 && run.shots.length === run.buyers;
  const lanes = useMemo(() => (complete ? toLanes(run.shots) : []), [complete, run.shots]);
  // The last verdict keeps its place while the next race runs, so the page does not jump.
  const results = useRef<{ run: Run; lanes: Lane[] } | null>(null);
  if (stage === "over" && complete) results.current = { run, lanes };
  const finished = useCallback(() => setStage("over"), []);
  const now = useReplay(lanes, stage === "replay", finished);

  const start = async () => {
    const abort = new AbortController();
    current.current = abort;
    setProblem(null);
    setPicked(null);
    setOwn(true);
    setRun({ ...NO_RUN, buyers });
    setStage("lining-up");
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
      setRun(results.current?.run ?? NO_RUN);
      setStage(results.current ? "over" : "empty");
    }
  };

  const busy = stage === "lining-up" || stage === "racing" || stage === "replay";

  return (
    <>
      <section className="wrap race">
        <h1>Try to sell one seat twice</h1>
        <div className="race-head">
          <p className="lead">
            This concert sale is open to attack. Send a crowd at one seat in the same instant and
            see what happened to every single request. If 2 people ever end up with the same seat,
            this page says so.
          </p>
          <Controls buyers={buyers} onChange={setBuyers} busy={busy} onStart={start} />
        </div>
        <div className="race-caption">
          <p role="status">{problem ?? statusText(stage, own, run.buyers, lanes)}</p>
          <ul aria-label="What the colours mean">
            <li data-lane="way">on the way</li>
            <li data-lane="served">being served</li>
            <li data-lane="line">in line for the seat</li>
            <li data-lane="won">got it</li>
          </ul>
        </div>
        <Strip lanes={lanes} linedUp={run.buyers || buyers} now={now} picked={picked} />
        {stage !== "empty" && (
          <Groups
            lanes={answeredBy(lanes, now)}
            payments={stage === "over" ? run.payments : null}
            picked={picked}
            onPick={setPicked}
          />
        )}
        {results.current && (
          <div className="results" data-ready={stage === "over"}>
            <Ruling run={results.current.run} />
            <AllRequests lanes={results.current.lanes} />
          </div>
        )}
      </section>
      <Bot />
      <Yourself />
    </>
  );
}

function statusText(stage: Stage, own: boolean, buyers: number, lanes: Lane[]): string {
  const duration = lastAnswer(lanes);
  switch (stage) {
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
  return (
    <div className="race-controls">
      <button type="button" className="button" disabled={props.busy} onClick={props.onStart}>
        Send {count(props.buyers)} buyers
      </button>
      <div className="race-buyers">
        <label htmlFor={id}>How many at once</label>
        <input
          id={id}
          type="range"
          min={10}
          max={500}
          step={10}
          value={props.buyers}
          style={{ "--at": `${((props.buyers - 10) / 490) * 100}%` } as React.CSSProperties}
          onChange={(event) => props.onChange(event.target.valueAsNumber)}
        />
      </div>
    </div>
  );
}

/** Counts the buyers who have their answer. During a replay that is a part of them. */
function Groups(props: {
  lanes: Lane[];
  /** Null until the race is over. */
  payments: Run["payments"] | null;
  picked: Outcome | null;
  onPick: (outcome: Outcome | null) => void;
}) {
  const { lanes, payments } = props;
  const over = payments !== null;
  const groups = tally(lanes);

  const group = (outcome: Outcome, title: string, text: string) => (
    <li>
      <button
        type="button"
        className="group"
        data-outcome={outcome}
        aria-pressed={props.picked === outcome}
        onClick={() => props.onPick(props.picked === outcome ? null : outcome)}
      >
        <span className="big">{count(groups[outcome])}</span>
        <strong>{title}</strong>
        <span className="muted">{text}</span>
      </button>
    </li>
  );

  return (
    <ul className="groups">
      {group("won", "got the seat", aboutTheWinner(lanes, payments))}
      {group(
        "waited",
        "stood in line and lost",
        over && groups.waited === 0
          ? "Nobody had to wait for a turn this time."
          : `They asked while the seat was still free and waited for their turn${over ? `, up to ${millis(longestLine(lanes))}` : ""}. When it came, the seat was gone.`,
      )}
      {group(
        "late",
        "found it taken",
        over && groups.late === 0
          ? "Nobody came after the seat was gone."
          : "The seat was gone before their request was read. They got their answer after one look, without waiting in line.",
      )}
      {groups.failed > 0 &&
        group(
          "failed",
          "got no clear answer",
          "An error or a broken connection. They may ask again with the same key and nothing is bought twice.",
        )}
    </ul>
  );
}

function aboutTheWinner(lanes: Lane[], payments: Run["payments"] | null): string {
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

function Ruling({ run }: { run: Run }) {
  if (!run.verdict) return <p className="ruling muted">The auditor is still checking.</p>;
  const { obstacle, newViolations, eventsChecked, requestsRead, secondsAfterTheRace } = run.verdict;
  if (obstacle) {
    return <p className="ruling">No verdict: the auditor says {obstacle}.</p>;
  }
  if (newViolations > 0) {
    return (
      <p className="ruling" data-broken="true">
        <strong>The auditor found {plural(newViolations, "violation")}.</strong> The evidence is
        frozen and a report is being written.
      </p>
    );
  }
  return (
    <p className="ruling">
      <strong>{sold(run.seat?.tickets ?? null)}</strong> The auditor, a separate program with its
      own copy of the rules, read {plural(requestsRead, "answer")} and{" "}
      {plural(eventsChecked, "change")} of seats within {secondsAfterTheRace.toFixed(1)} s of the
      race and found nothing wrong.
    </p>
  );
}

/** From the tickets that the buyers can show, because an auditor is also happy without a sale. */
function sold(tickets: number | null): string {
  if (tickets === null) return "Not sold twice.";
  if (tickets === 0) return "Not sold.";
  return tickets === 1 ? "Sold once." : `Sold ${plural(tickets, "time")}.`;
}
