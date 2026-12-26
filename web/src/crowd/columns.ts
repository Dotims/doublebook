import type { Spot } from "./formation.ts";

/** Distance between two people who stand in columns, in halves of the shoulders. */
export const COLUMN = 2.1;
export const RANK = 2.35;

/**
 * Those who came at about the same time stand one behind another, the first one at the bottom. So
 * nobody has to pass somebody who stands already.
 */
export function columns(places: number[], width: number, size: number): Spot[] {
  const most = Math.max(1, Math.floor(width / (COLUMN * size)));
  const ranks = new Map<number, number>();
  const spots: Spot[] = [];
  for (const i of places.map((_, i) => i).sort((a, b) => places[a] - places[b])) {
    const column = Math.min(most - 1, Math.max(0, Math.floor(places[i] * most)));
    const rank = ranks.get(column) ?? 0;
    ranks.set(column, rank + 1);
    spots[i] = { x: ((column + 0.5) / most) * width, y: -(rank + 0.5) * RANK * size };
  }
  return spots;
}

/** How far the longest column reaches. */
export const depthOf = (spots: Spot[], size: number) =>
  spots.reduce((deepest, { y }) => Math.max(deepest, -y + (RANK / 2) * size), 0);

/** The largest people whose columns are not longer than that. */
export function sizeFor(
  groups: number[][],
  width: number,
  longest: number,
  { least, most }: { least: number; most: number },
): number {
  for (let size = most; size > least; size -= 0.25) {
    if (groups.every((places) => depthOf(columns(places, width, size), size) <= longest)) {
      return size;
    }
  }
  return least;
}
