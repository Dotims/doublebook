/** One request of a race, as the attack service reports it. Times are in ms since the start. */
export interface Shot {
  buyer: number;
  startMs: number;
  /** When the core picked the request up, by the core's clock. */
  coreMs: number | null;
  endMs: number;
  status: number;
  code: string;
  refusedBy: "" | "look" | "guard";
  phases: Partial<Record<Phase, number>>;
}

/** What the core does with a hold, in this order. */
type Phase = "look" | "connection" | "write" | "lock" | "claim" | "end";
const BEFORE_THE_LINE: Phase[] = ["look", "connection", "write"];

/**
 * won: got the seat. waited: stood in line for it and lost. late: found it taken.
 * failed: no clear answer, which is worth showing because it never means "sold".
 */
export type Outcome = "won" | "waited" | "late" | "failed";

export interface Lane {
  shot: Shot;
  outcome: Outcome;
  start: number;
  /** The core had the request from here to done. The rest is the way there and back. */
  core: number;
  lineFrom: number;
  lineTo: number;
  done: number;
  end: number;
}

/** In the order in which the core finished with them, so nobody is ahead of the winner. */
export function toLanes(shots: Shot[]): Lane[] {
  const shift = clockShift(shots);
  return shots
    .map((shot) => toLane(shot, shift))
    .sort((a, b) => a.done - b.done || a.shot.buyer - b.shot.buyer);
}

const inCore = (shot: Shot) => Object.values(shot.phases).reduce((sum, ms) => sum + ms, 0);

const clamp = (value: number, least: number, most: number) =>
  Math.max(least, Math.min(most, value));

/**
 * The core has a clock of its own. Its work lies inside the request, so every request limits how
 * far the 2 clocks can be apart. The shift is 0 if they agree.
 */
function clockShift(shots: Shot[]): number {
  let least = Number.NEGATIVE_INFINITY;
  let most = Number.POSITIVE_INFINITY;
  for (const shot of shots) {
    if (shot.coreMs === null) continue;
    least = Math.max(least, shot.startMs - shot.coreMs);
    most = Math.min(most, shot.endMs - inCore(shot) - shot.coreMs);
  }
  return least > most ? (least + most) / 2 : clamp(0, least, most);
}

function toLane(shot: Shot, shift: number): Lane {
  const latest = Math.max(shot.startMs, shot.endMs - inCore(shot));
  const core = clamp((shot.coreMs ?? latest) + shift, shot.startMs, latest);
  const lineFrom = core + BEFORE_THE_LINE.reduce((sum, name) => sum + (shot.phases[name] ?? 0), 0);
  return {
    shot,
    outcome: outcomeOf(shot),
    start: shot.startMs,
    core,
    lineFrom: Math.min(shot.endMs, lineFrom),
    lineTo: Math.min(shot.endMs, lineFrom + (shot.phases.lock ?? 0)),
    done: Math.min(shot.endMs, core + inCore(shot)),
    end: shot.endMs,
  };
}

function outcomeOf(shot: Shot): Outcome {
  if (shot.status === 201) return "won";
  if (shot.status !== 409) return "failed";
  return shot.refusedBy === "guard" ? "waited" : "late";
}

export function tally(lanes: Lane[]): Record<Outcome, number> {
  const count = { won: 0, waited: 0, late: 0, failed: 0 };
  for (const lane of lanes) count[lane.outcome]++;
  return count;
}

/** The core had stored the hold by then. The winner hears about it a little later. */
export const seatGoneAt = (lanes: Lane[]): number | null =>
  lanes.find((lane) => lane.outcome === "won")?.done ?? null;

export const lastAnswer = (lanes: Lane[]): number => Math.max(0, ...lanes.map((lane) => lane.end));

/** The buyers who have their answer by then. */
export const answeredBy = (lanes: Lane[], now: number): Lane[] =>
  lanes.filter((lane) => lane.end <= now);

export function longestLine(lanes: Lane[]): number {
  return Math.max(
    0,
    ...lanes.filter((l) => l.outcome === "waited").map((l) => l.lineTo - l.lineFrom),
  );
}

/** Round values that cover the race, in at most this many steps. */
export function ticks(duration: number, most: number): number[] {
  const power = 10 ** Math.floor(Math.log10(duration / most));
  const step = [1, 2, 5, 10].map((n) => n * power).find((n) => duration / n <= most) ?? 10 * power;
  return Array.from({ length: Math.floor(duration / step) + 1 }, (_, i) => i * step);
}

export function verdictOf({ outcome, shot }: Lane): string {
  switch (outcome) {
    case "won":
      return "got the seat";
    case "waited":
      return "stood in line and lost";
    case "late":
      return "found it taken";
    case "failed":
      return `got no clear answer (${shot.status || shot.code})`;
  }
}
