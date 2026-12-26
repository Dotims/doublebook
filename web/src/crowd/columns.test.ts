import { describe, expect, it } from "vitest";
import { columns, depthOf, sizeFor } from "./columns";

describe("columns of people", () => {
  it("put those who came together one behind another", () => {
    const [first, second, later] = columns([0.5, 0.5, 0.9], 400, 10);
    expect(second.x).toBe(first.x);
    expect(second.y).toBeLessThan(first.y);
    expect(later.x).toBeGreaterThan(first.x);
    expect(later.y).toBe(first.y);
  });

  it("have the first one at the bottom, whatever the order of the list", () => {
    const [late, early] = columns([0.52, 0.5], 400, 10);
    expect(late.x).toBe(early.x);
    expect(late.y).toBeLessThan(early.y);
  });

  it("stay within the width, also at the very end", () => {
    for (const { x } of columns([0, 0.01, 0.99, 1], 300, 12)) {
      expect(x).toBeGreaterThan(0);
      expect(x).toBeLessThan(300);
    }
  });

  it("have one place each", () => {
    const spots = columns(
      Array.from({ length: 200 }, (_, i) => (i % 40) / 40),
      500,
      8,
    );
    expect(new Set(spots.map(({ x, y }) => `${x} ${y}`)).size).toBe(200);
  });

  it("are as large as the room allows", () => {
    const crowd = [Array.from({ length: 300 }, (_, i) => i / 300)];
    const limits = { least: 3, most: 10 };
    const size = sizeFor(crowd, 500, 120, limits);
    expect(size).toBeGreaterThan(3);
    expect(size).toBeLessThan(10);
    expect(depthOf(columns(crowd[0], 500, size), size)).toBeLessThanOrEqual(120);
    expect(depthOf(columns(crowd[0], 500, size + 0.25), size + 0.25)).toBeGreaterThan(120);
    expect(sizeFor([[0.5]], 500, 120, limits)).toBe(10);
    expect(sizeFor(crowd, 500, 1, limits)).toBe(3);
  });

  it("are not there for nobody", () => {
    expect(columns([], 500, 10)).toEqual([]);
    expect(depthOf([], 10)).toBe(0);
  });
});
