import { describe, expect, it } from "vitest";
import { FRONT_ROW, Hall, type Section } from "./hall";

const section = (name: string, firstSeat: number, priceCents: number): Section => ({
  name,
  firstSeat,
  rows: 25,
  cols: 40,
  priceCents,
});
const hall = new Hall([
  section("A", 1, 17000),
  section("B", 1001, 15000),
  section("C", 2001, 13000),
  section("D", 3001, 11000),
  section("E", 4001, 9000),
]);

describe("the hall", () => {
  it("puts the dearest section in the middle", () => {
    expect(hall.wedges.map((wedge) => wedge.name)).toEqual(["D", "B", "A", "C", "E"]);
  });

  it("finds every seat at the place where it draws it", () => {
    for (let seat = 1; seat <= hall.seats; seat++) {
      expect(hall.seatAt(hall.polar(seat))).toBe(seat);
    }
  });

  it("has no seat in the aisle, on the stage and behind the last row", () => {
    const [first, second] = hall.wedges;
    expect(
      hall.seatAt({ angle: (first.right + second.left) / 2, radius: FRONT_ROW + 1 }),
    ).toBeNull();
    expect(hall.seatAt({ angle: Math.PI / 2, radius: FRONT_ROW - 1 })).toBeNull();
    expect(hall.seatAt({ angle: Math.PI / 2, radius: hall.radius + 1 })).toBeNull();
  });

  it("names a seat by section, row and number", () => {
    expect(hall.place(1054)).toMatchObject({ section: { name: "B" }, row: 2, col: 14 });
  });
});

describe("arrow keys", () => {
  it("cross the aisle and stop at the walls", () => {
    expect(hall.step(1, -1, 0)).toBe(1040);
    expect(hall.step(1040, 1, 0)).toBe(1);
    expect(hall.step(3001, -1, 0)).toBe(3001);
    expect(hall.step(1, 0, -1)).toBe(1);
    expect(hall.step(1, 0, 1)).toBe(41);
  });
});

describe("seats together", () => {
  it("are the middle of the front row when everything is free", () => {
    expect(hall.together(2, () => true, null)).toEqual([20, 21]);
  });

  it("are never split by a taken seat or an aisle", () => {
    const taken = new Set([20, 21, 1, 5, 9]);
    const seats = hall.together(4, (seat) => !taken.has(seat), "A") ?? [];
    expect(seats).toHaveLength(4);
    expect(seats.some((seat) => taken.has(seat))).toBe(false);
    expect(new Set(seats.map((seat) => hall.place(seat).row)).size).toBe(1);
  });

  it("are not found when the section has no such gap", () => {
    expect(hall.together(2, (seat) => seat % 2 === 0, "C")).toBeNull();
  });
});
