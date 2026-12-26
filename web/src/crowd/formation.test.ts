import { describe, expect, it } from "vitest";
import { formation, Grid, lettering, random, type Spot } from "./formation";
import { LETTERS } from "./letters";

const box = { x: 40, y: 20, width: 830, height: 440 };

/** By the number of outlines around a point. The feet may stand on the edge. */
const isPainted = ({ x, y }: Spot, contours: Spot[][]) =>
  [0, 2, -2].some((dx) => [0, 2, -2].some((dy) => isInside({ x: x + dx, y: y + dy }, contours)));

function isInside({ x, y }: Spot, contours: Spot[][]): boolean {
  let turns = 0;
  for (const contour of contours) {
    contour.forEach((a, i) => {
      const b = contour[(i + 1) % contour.length];
      if (a.y <= y === b.y <= y) return;
      if (a.x + ((y - a.y) / (b.y - a.y)) * (b.x - a.x) < x) turns += b.y > a.y ? 1 : -1;
    });
  }
  return turns !== 0;
}

function closestPair(spots: Spot[]): number {
  let closest = Number.POSITIVE_INFINITY;
  spots.forEach((a, i) => {
    for (const b of spots.slice(i + 1))
      closest = Math.min(closest, Math.hypot(a.x - b.x, a.y - b.y));
  });
  return closest;
}

describe("letters on the floor", () => {
  it("has an outline for every letter that the page writes", () => {
    for (const letter of "0123456789SOLDONCENOTTWICETIMES") expect(LETTERS[letter]).toBeDefined();
  });

  it("fills the box and stays inside of it", () => {
    for (const lines of [["200"], ["10"], ["SOLD", "ONCE"], ["SOLD", "14 TIMES"]]) {
      const all = lettering(lines, box).contours.flat();
      const [xs, ys] = [all.map(({ x }) => x), all.map(({ y }) => y)];
      expect(Math.min(...xs)).toBeCloseTo(box.x, 5);
      expect(Math.max(...xs)).toBeLessThanOrEqual(box.x + box.width + 0.001);
      expect(Math.min(...ys)).toBeGreaterThan(box.y - 10);
      expect(Math.max(...ys)).toBeLessThan(box.y + box.height + 10);
    }
  });
});

describe("people on the letters", () => {
  it.each([10, 90, 200, 500])("finds a place on the paint for each of %i people", (people) => {
    const letters = lettering([`${people}`], box);
    const { spots, size } = formation(letters, people, 15);
    expect(spots).toHaveLength(people);
    expect(spots.filter((spot) => !isPainted(spot, letters.contours))).toEqual([]);
    expect(closestPair(spots)).toBeGreaterThan(size);
  });

  it("makes people smaller only when there is no room", () => {
    const letters = lettering(["500"], box);
    const [few, many] = [20, 500].map((people) => formation(letters, people, 15).size);
    expect(few).toBe(15);
    expect(many).toBeLessThan(10);
  });

  it("puts the same crowd in the same places every time", () => {
    const letters = lettering(["SOLD", "ONCE"], box);
    expect(formation(letters, 199, 15)).toEqual(formation(letters, 199, 15));
  });

  it("needs nobody", () => {
    expect(formation(lettering(["404"], box), 0, 15)).toEqual({ spots: [], size: 15 });
  });
});

describe("the search for neighbours", () => {
  const rand = random(3);
  const spots = Array.from({ length: 300 }, () => ({ x: rand() * 900 - 200, y: rand() * 400 }));
  const near = new Grid(spots, 30);

  it("finds the same person as asking everybody", () => {
    for (let i = 0; i < 100; i++) {
      const at = { x: rand() * 900 - 200, y: rand() * 400 };
      const far = (k: number) => Math.hypot(spots[k].x - at.x, spots[k].y - at.y);
      const best = Math.min(...spots.map((_, k) => far(k)));
      expect(far(near.closest(at.x, at.y))).toBeCloseTo(best, 6);
    }
  });

  it("visits everybody within a cell", () => {
    const visited = new Set<number>();
    near.around(100, 200, (i) => visited.add(i));
    spots.forEach(({ x, y }, i) => {
      if (Math.hypot(x - 100, y - 200) < 30) expect(visited).toContain(i);
    });
  });

  it("answers from far away, and for an empty floor", () => {
    expect(near.closest(9000, -9000)).toBeGreaterThanOrEqual(0);
    expect(new Grid([], 30).closest(0, 0)).toBe(-1);
  });
});
