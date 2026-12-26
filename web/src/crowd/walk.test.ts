import { describe, expect, it } from "vitest";
import { assign, crescent, newcomer, queue, turned, type Walker, walk } from "./walk";

const SIZE = 10;
const FRAME = 1 / 60;

function until(walkers: Walker[], seconds: number, look: () => void = () => {}): number {
  for (let i = 0; i < seconds * 60; i++) {
    look();
    if (!walk(walkers, FRAME, SIZE)) return i / 60;
  }
  return Number.POSITIVE_INFINITY;
}

const apart = (a: { x: number; y: number }, b: { x: number; y: number }) =>
  Math.hypot(a.x - b.x, a.y - b.y);

describe("a step", () => {
  it("brings somebody to the goal, where they stand still and look ahead", () => {
    const who = newcomer({ x: 0, y: 0 }, { x: 300, y: -120 }, 0);
    expect(until([who], 5)).toBeLessThan(3);
    expect(apart(who, who.goal)).toBeLessThan(1);
    expect(who.face).toBeCloseTo(who.rest, 1);
    expect(who.stride).toBeLessThan(0.1);
  });

  it("is over at once for those who are there", () => {
    expect(walk([newcomer({ x: 5, y: 5 }, { x: 5, y: 5 }, 0)], FRAME, SIZE)).toBe(false);
  });

  it("does not lead through somebody else", () => {
    const [a, b] = [
      newcomer({ x: 0, y: 1 }, { x: 200, y: 0 }, 0),
      newcomer({ x: 200, y: 0 }, { x: 0, y: 1 }, 0),
    ];
    let closest = Number.POSITIVE_INFINITY;
    until([a, b], 6, () => {
      closest = Math.min(closest, apart(a, b));
    });
    expect(closest).toBeGreaterThan(SIZE * 0.8);
    expect(apart(a, a.goal)).toBeLessThan(1);
    expect(apart(b, b.goal)).toBeLessThan(1);
  });

  it("does not move those who stand in the way", () => {
    const stands = newcomer({ x: 100, y: 4 }, { x: 100, y: 4 }, 0);
    until([newcomer({ x: 0, y: 0 }, { x: 200, y: 0 }, 0), stands], 5);
    expect(stands).toMatchObject({ x: 100, y: 4 });
  });

  it("turns the short way round", () => {
    expect(turned(3, -3)).toBeCloseTo(2 * Math.PI - 6);
    expect(turned(-3, 3)).toBeCloseTo(6 - 2 * Math.PI);
    expect(turned(1, 1.5)).toBeCloseTo(0.5);
    expect(turned(0.5, 0.5 + 8 * Math.PI)).toBeCloseTo(0);
  });
});

describe("places", () => {
  const middle = { x: 500, y: 300 };

  it("go to the closest people, and the others hear that there is none for them", () => {
    const people = [0, 100, 200].map((x) => newcomer({ x, y: 0 }, { x, y: 0 }, 0));
    const spots = [
      { x: 190, y: 0 },
      { x: 10, y: 0 },
    ];
    const { without, open } = assign(people, spots);
    expect([people[2].goal, people[0].goal]).toEqual(spots);
    expect(without).toEqual([people[1]]);
    expect(open).toEqual([]);
  });

  it("stay open when there are too few people", () => {
    const spots = [
      { x: 0, y: 0 },
      { x: 50, y: 0 },
    ];
    const { without, open } = assign([newcomer({ x: 0, y: 0 }, { x: 0, y: 0 }, 0)], spots);
    expect(without).toEqual([]);
    expect(open).toEqual([spots[1]]);
  });

  it("around the light are outside of it, apart from each other and where people may stand", () => {
    const free = ({ y }: { y: number }) => y > 100 && y < 500;
    const spots = crescent(200, middle, 150, SIZE, Math.PI, free);
    expect(spots).toHaveLength(200);
    expect(spots.every(free)).toBe(true);
    spots.forEach((spot, i) => {
      expect(apart(spot, middle)).toBeGreaterThan(150 + SIZE);
      for (const other of spots.slice(i + 1)) expect(apart(spot, other)).toBeGreaterThan(SIZE);
    });
  });

  it("around the light can be too few", () => {
    expect(crescent(50, middle, 150, SIZE, 0, () => false)).toEqual([]);
  });

  it("in a line start next to the chair and follow one after another", () => {
    const line = queue(12, middle, 60, SIZE, Math.PI);
    const far = line.map((spot) => apart(spot, middle));
    expect(far).toEqual(far.toSorted((a, b) => a - b));
    for (let i = 1; i < line.length; i++) {
      expect(apart(line[i], line[i - 1]) / SIZE).toBeGreaterThan(2);
      expect(apart(line[i], line[i - 1]) / SIZE).toBeLessThan(3);
    }
  });
});
