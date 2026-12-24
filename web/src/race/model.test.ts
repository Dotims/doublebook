import { describe, expect, it } from "vitest";
import {
  answeredBy,
  lastAnswer,
  longestLine,
  type Shot,
  seatGoneAt,
  tally,
  ticks,
  toLanes,
} from "./model";

const shot = (buyer: number, end: number, rest: Partial<Shot>): Shot => ({
  buyer,
  startMs: 1,
  coreMs: end - 2,
  endMs: end,
  status: 409,
  code: "SEATS_TAKEN",
  refusedBy: "look",
  phases: { look: 2 },
  ...rest,
});

const winner = shot(7, 100, {
  coreMs: 40,
  status: 201,
  code: "",
  refusedBy: "",
  phases: { look: 2, connection: 1, write: 7, lock: 5, claim: 5, end: 30 },
});
const waited = shot(3, 98, {
  coreMs: 21,
  refusedBy: "guard",
  phases: { look: 2, connection: 0, write: 8, lock: 60, claim: 3, end: 1 },
});

describe("lanes", () => {
  it("come in the order in which the core finished and keep each buyer's outcome", () => {
    const failed = shot(2, 99, { status: 502, coreMs: null, phases: {} });
    const lanes = toLanes([shot(1, 120, {}), failed, waited, winner]);

    expect(lanes.map((lane) => [lane.shot.buyer, lane.outcome])).toEqual([
      [7, "won"],
      [3, "waited"],
      [2, "failed"],
      [1, "late"],
    ]);
    expect(tally(lanes)).toEqual({ won: 1, waited: 1, late: 1, failed: 1 });
  });

  it("place the time in line where the core says, however late the answer was read", () => {
    for (const endMs of [98, 300]) {
      const [lane] = toLanes([{ ...waited, endMs }]);

      expect([lane.core, lane.lineFrom, lane.lineTo, lane.done]).toEqual([21, 31, 91, 95]);
      expect(longestLine([lane])).toBe(60);
    }
  });

  it("are right even if the core's clock is far off", () => {
    const asMeasured = [winner, waited, shot(1, 120, {}), shot(4, 30, { startMs: 28 })];
    const clockAhead = asMeasured.map((s) => ({ ...s, coreMs: (s.coreMs ?? 0) + 5000 }));

    const lanes = toLanes(clockAhead);

    expect(lanes.map((lane) => lane.core)).toEqual(toLanes(asMeasured).map((lane) => lane.core));
  });

  it("stay inside their request when no shift fits all of them", () => {
    const early = shot(1, 10, { startMs: 5, coreMs: 0 });
    const late = shot(2, 10, { startMs: 5, coreMs: 20 });

    for (const lane of toLanes([early, late])) {
      expect(lane.core).toBeGreaterThanOrEqual(lane.start);
      expect(lane.done).toBeLessThanOrEqual(lane.end);
    }
  });
});

describe("the counters of a replay", () => {
  it("grow with the answers and end where the result is", () => {
    const failed = shot(2, 140, { status: 502, coreMs: null, phases: {} });
    const lanes = toLanes([winner, waited, shot(1, 120, {}), shot(4, 130, {}), failed]);
    const at = (now: number) => tally(answeredBy(lanes, now));

    expect(at(0)).toEqual({ won: 0, waited: 0, late: 0, failed: 0 });
    expect(at(99)).toEqual({ won: 0, waited: 1, late: 0, failed: 0 });
    expect(at(100)).toEqual({ won: 1, waited: 1, late: 0, failed: 0 });
    expect(at(125)).toEqual({ won: 1, waited: 1, late: 1, failed: 0 });
    expect(at(lastAnswer(lanes))).toEqual(tally(lanes));
    expect(at(Number.POSITIVE_INFINITY)).toEqual(tally(lanes));
  });
});

describe("the moment the seat is gone", () => {
  it("is when the core had stored the hold, before the winner heard of it", () => {
    expect(seatGoneAt(toLanes([winner, waited]))).toBe(90);
  });

  it("is unknown when nobody got the seat", () => {
    expect(seatGoneAt(toLanes([waited]))).toBeNull();
  });
});

describe("ticks", () => {
  it.each([
    [8, [0, 2, 4, 6, 8]],
    [579, [0, 100, 200, 300, 400, 500]],
    [1790, [0, 500, 1000, 1500]],
  ])("cover %d ms with a few round values", (duration, expected) => {
    expect(ticks(duration, 7)).toEqual(expected);
  });
});
