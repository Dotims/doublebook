import type { Hall } from "./hall";

const list = new Intl.ListFormat("en", { type: "conjunction" });

export function seatName(hall: Hall, seat: number): string {
  const { section, row, col } = hall.place(seat);
  return `${section.name} row ${row} seat ${col}`;
}

/** Seats of one row are named together: "B row 19 seats 20 and 21". */
export function seatNames(hall: Hall, seats: Iterable<number>): string {
  const rows = new Map<string, string[]>();
  for (const seat of [...seats].sort((a, b) => a - b)) {
    const { section, row, col } = hall.place(seat);
    const name = `${section.name} row ${row}`;
    rows.set(name, [...(rows.get(name) ?? []), String(col)]);
  }
  return [...rows]
    .map(([row, cols]) => `${row} ${cols.length === 1 ? "seat" : "seats"} ${list.format(cols)}`)
    .join(", ");
}
