import { describe, expect, it } from "vitest";
import { Seats } from "./seats";

describe("live seats", () => {
  it("announce only what really changed", () => {
    const seats = new Seats();
    const heard: [number[], boolean][] = [];
    seats.onChange((changed, first) => heard.push([changed, first]));

    seats.snapshot("FFHS");
    seats.change({ F: [], H: [1], S: [4] });
    seats.change({ F: [], H: [1], S: [] });

    expect(heard).toEqual([
      [[1, 2, 3, 4], true],
      [[1], false],
    ]);
    expect(seats.getCounts()).toEqual({ free: 1, held: 2, sold: 1 });
  });

  it("catch up after a lost connection without pretending that every seat is new", () => {
    const seats = new Seats();
    seats.snapshot("FFFF");
    const heard: number[][] = [];
    seats.onChange((changed) => heard.push(changed));

    seats.snapshot("FSFH");

    expect(heard).toEqual([[2, 4]]);
    expect(seats.isFree(1)).toBe(true);
    expect(seats.isFree(2)).toBe(false);
  });
});
