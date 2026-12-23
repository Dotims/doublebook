import { expect, it } from "vitest";
import { Hall } from "./hall";
import { seatNames } from "./names";

const hall = new Hall([
  { name: "A", firstSeat: 1, rows: 3, cols: 10, priceCents: 200 },
  { name: "B", firstSeat: 31, rows: 3, cols: 10, priceCents: 100 },
]);

it("names the seats of one row together", () => {
  expect(seatNames(hall, [7])).toBe("A row 1 seat 7");
  expect(seatNames(hall, [36, 35])).toBe("B row 1 seats 5 and 6");
  expect(seatNames(hall, [1, 2, 41])).toBe("A row 1 seats 1 and 2, B row 2 seat 1");
});
