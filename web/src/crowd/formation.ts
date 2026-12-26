import { CAP_HEIGHT, LETTERS } from "./letters.ts";

export interface Spot {
  x: number;
  y: number;
}

export interface Box extends Spot {
  width: number;
  height: number;
}

/** Letters painted on the floor. */
export interface Lettering {
  /** SVG path data. */
  paint: string;
  contours: Spot[][];
  /** The painted area. */
  area: number;
}

/** A place on the paint for everybody. */
export interface Formation {
  spots: Spot[];
  /** Half of a person's shoulders. */
  size: number;
}

const TRACKING = -8;
const LINE_GAP = 150;
/** The letters are wide and their strokes uneven. Higher letters have even ones. */
const STRETCH = { least: 1.25, most: 1.65 };
/** People look to the right, so they need more room beside each other than one behind another. */
const SHOULDERS = 1.3;
/** Half of the shoulders as a part of the distance between two people. */
const SIZE = 0.46;
/** Points of the paint. More than 5000 take longer than a frame, and nobody could see it. */
const POINTS = 5000;
const FOR_EACH = { least: 10, most: 40 };
const ROUNDS = 12;

/** The same numbers every time, so the same crowd always stands in the same way. */
export function random(seed: number): () => number {
  let state = seed;
  return () => {
    state = (state * 16807) % 2147483647;
    return (state - 1) / 2147483646;
  };
}

const between = (value: number, least: number, most: number) =>
  Math.max(least, Math.min(most, value));

/** The lines as large as the box allows, from its left side and in the middle of its height. */
export function lettering(lines: string[], box: Box): Lettering {
  const drawn = lines.map(outline);
  const widest = Math.max(...drawn.map((line) => line.right - line.left));
  const tall = lines.length * CAP_HEIGHT + (lines.length - 1) * LINE_GAP;
  const scale = Math.min(box.width / widest, box.height / (tall * STRETCH.least));
  const stretch = between(box.height / (tall * scale), STRETCH.least, STRETCH.most);
  const top = box.y + (box.height - tall * scale * stretch) / 2;
  const contours = drawn.flatMap((line, i) =>
    line.contours.map((contour) =>
      contour.map(({ x, y }) => ({
        x: box.x + (x - line.left) * scale,
        y: top + (y + i * (CAP_HEIGHT + LINE_GAP)) * scale * stretch,
      })),
    ),
  );
  return { paint: contours.map(pathOf).join(""), contours, area: areaOf(contours) };
}

/** Everybody has the same room. Nobody is larger than that, however few there are. */
export function formation(letters: Lettering, people: number, largest: number): Formation {
  if (people === 0) return { spots: [], size: largest };
  const pitch = Math.sqrt(letters.area / people);
  const forEach = between(POINTS / people, FOR_EACH.least, FOR_EACH.most);
  const grain = pitch / Math.sqrt(forEach);
  const points = inside(letters.contours, grain);
  return { spots: spread(points, people, pitch, grain / 2), size: Math.min(largest, pitch * SIZE) };
}

interface Line {
  contours: Spot[][];
  left: number;
  right: number;
}

function outline(text: string): Line {
  const contours: Spot[][] = [];
  let at = 0;
  for (const letter of text) {
    const [width, path] = LETTERS[letter] ?? [300, ""];
    contours.push(...flatten(path).map((c) => c.map(({ x, y }) => ({ x: x + at, y }))));
    at += width + TRACKING;
  }
  const xs = contours.flat().map(({ x }) => x);
  return { contours, left: Math.min(...xs), right: Math.max(...xs) };
}

/** An outline of straight lines. The curves are short enough for 8 of them. */
function flatten(path: string): Spot[][] {
  const contours: Spot[][] = [];
  let from: Spot = { x: 0, y: 0 };
  for (const [, command, values] of path.matchAll(/([MLQ])([^MLQZ]*)/g)) {
    const n = values.split(",").map(Number);
    const to = { x: n[n.length - 2], y: n[n.length - 1] };
    if (command === "M") contours.push([]);
    const contour = contours[contours.length - 1];
    if (command === "Q") {
      for (let i = 1; i < 8; i++) {
        const t = i / 8;
        const bend = (a: number, b: number, c: number) =>
          (1 - t) ** 2 * a + 2 * (1 - t) * t * b + t ** 2 * c;
        contour.push({ x: bend(from.x, n[0], to.x), y: bend(from.y, n[1], to.y) });
      }
    }
    contour.push(to);
    from = to;
  }
  return contours;
}

/** Holes turn the other way round, so they subtract themselves. */
function areaOf(contours: Spot[][]): number {
  let twice = 0;
  for (const contour of contours) {
    contour.forEach((a, i) => {
      const b = contour[(i + 1) % contour.length];
      twice += a.x * b.y - b.x * a.y;
    });
  }
  return Math.abs(twice) / 2;
}

const round = (value: number) => Math.round(value * 10) / 10;
const pathOf = (contour: Spot[]) =>
  `M${contour.map(({ x, y }) => `${round(x)} ${round(y)}`).join("L")}Z`;

/** A grid of points on everything that the contours enclose. */
export function inside(contours: Spot[][], step: number): Spot[] {
  const ys = contours.flat().map(({ y }) => y);
  const points: Spot[] = [];
  for (let y = Math.min(...ys) + step / 2; y < Math.max(...ys); y += step) {
    const crossings: { x: number; turn: number }[] = [];
    for (const contour of contours) {
      contour.forEach((a, i) => {
        const b = contour[(i + 1) % contour.length];
        if (a.y <= y === b.y <= y) return;
        const x = a.x + ((y - a.y) / (b.y - a.y)) * (b.x - a.x);
        crossings.push({ x, turn: b.y > a.y ? 1 : -1 });
      });
    }
    crossings.sort((a, b) => a.x - b.x);
    let turns = 0;
    crossings.forEach(({ x, turn }, i) => {
      turns += turn;
      if (turns === 0) return;
      const first = Math.ceil(x / step - 0.5);
      for (let k = first; (k + 0.5) * step < crossings[i + 1].x; k++) {
        points.push({ x: (k + 0.5) * step, y });
      }
    });
  }
  return points;
}

/** Puts people on the points so that everybody has the same room (Lloyd's algorithm). */
function spread(points: Spot[], people: number, pitch: number, grain: number): Spot[] {
  const step = pitch / 8;
  const wide = points
    .map(({ x, y }) => ({ x: x * SHOULDERS, y }))
    .map((point) => ({ point, at: alongCurve(point.x / step, point.y / step) }))
    .sort((a, b) => a.at - b.at)
    .map(({ point }) => point);
  const paint = new Grid(wide, step * 4);
  // The middle of a group can lie between two letters.
  const onPaint = (x: number, y: number): Spot => {
    const closest = wide[paint.closest(x, y)];
    const off = Math.max(Math.abs(closest.x - x) / SHOULDERS, Math.abs(closest.y - y));
    return off > grain ? { ...closest } : { x, y };
  };
  // Equal parts of the curve are equal parts of the paint, so everybody starts close to the end.
  const spots = Array.from({ length: people }, (_, i) => {
    const from = Math.floor((i * wide.length) / people);
    const { x, y } = middle(wide, from, Math.floor(((i + 1) * wide.length) / people));
    return onPaint(x, y);
  });
  for (let round = 0; round < ROUNDS; round++) {
    const near = new Grid(spots, pitch * 1.25);
    const sums = spots.map(() => ({ x: 0, y: 0, n: 0 }));
    for (const { x, y } of wide) {
      const sum = sums[near.closest(x, y)];
      sum.x += x;
      sum.y += y;
      sum.n++;
    }
    sums.forEach(({ x, y, n }, i) => {
      if (n > 0) spots[i] = onPaint(x / n, y / n);
    });
  }
  return spots.map(({ x, y }) => ({ x: x / SHOULDERS, y }));
}

function middle(points: Spot[], from: number, to: number): Spot {
  let [x, y] = [0, 0];
  for (let i = from; i < to; i++) {
    x += points[i].x;
    y += points[i].y;
  }
  return { x: x / (to - from), y: y / (to - from) };
}

/** How far a point is along a Hilbert curve, which visits neighbours one after another. */
function alongCurve(x: number, y: number): number {
  let [column, row, along] = [Math.floor(x), Math.floor(y), 0];
  for (let side = 2048; side > 0; side >>= 1) {
    const right = (column & side) > 0 ? 1 : 0;
    const down = (row & side) > 0 ? 1 : 0;
    along += side * side * ((3 * right) ^ down);
    if (down) continue;
    if (right) [column, row] = [side - 1 - (column & (side - 1)), side - 1 - (row & (side - 1))];
    [column, row] = [row, column];
  }
  return along;
}

/** Finds who is close without asking everybody. Runs in every frame, so it has only flat arrays. */
export class Grid {
  private readonly all: Spot[];
  private cell: number;
  private left = Number.POSITIVE_INFINITY;
  private top = Number.POSITIVE_INFINITY;
  private columns = 1;
  private rows = 1;
  /** The last one in every cell, and for everybody the one before in the same cell. */
  private readonly last: Int32Array;
  private readonly before: Int32Array;

  constructor(all: Spot[], cell: number) {
    this.all = all;
    this.cell = cell;
    let [right, bottom] = [Number.NEGATIVE_INFINITY, Number.NEGATIVE_INFINITY];
    for (const { x, y } of all) {
      this.left = Math.min(this.left, x);
      this.top = Math.min(this.top, y);
      right = Math.max(right, x);
      bottom = Math.max(bottom, y);
    }
    if (all.length > 0) {
      const enough = Math.sqrt(((right - this.left) * (bottom - this.top)) / (all.length * 16));
      this.cell = Math.max(cell, enough);
      this.columns = this.column(right) + 1;
      this.rows = this.row(bottom) + 1;
    }
    this.last = new Int32Array(this.columns * this.rows).fill(-1);
    this.before = new Int32Array(all.length);
    all.forEach(({ x, y }, i) => {
      const at = this.row(y) * this.columns + this.column(x);
      this.before[i] = this.last[at];
      this.last[at] = i;
    });
  }

  private column(x: number) {
    return Math.floor((x - this.left) / this.cell);
  }

  private row(y: number) {
    return Math.floor((y - this.top) / this.cell);
  }

  /** Everybody closer than a cell, and some others. */
  around(x: number, y: number, visit: (index: number) => void) {
    this.visit(x, y, 1, visit);
  }

  /** Who is the closest, or -1 if nobody is there at all. */
  closest(x: number, y: number): number {
    let [best, least] = [-1, Number.POSITIVE_INFINITY];
    const compare = (i: number) => {
      const { x: otherX, y: otherY } = this.all[i];
      const off = (otherX - x) * (otherX - x) + (otherY - y) * (otherY - y);
      if (off < least) [best, least] = [i, off];
    };
    const [column, row] = [this.column(x), this.row(y)];
    const farthest = Math.max(column, row, this.columns - column, this.rows - row);
    for (let reach = 1; reach < farthest * 2 + 2; reach *= 2) {
      this.visit(x, y, reach, compare);
      // Nobody outside of these cells can be closer than their edge.
      if (least <= (reach * this.cell) ** 2) break;
    }
    return best;
  }

  private visit(x: number, y: number, reach: number, visit: (index: number) => void) {
    const [column, row] = [this.column(x), this.row(y)];
    const to = Math.min(this.columns - 1, column + reach);
    const down = Math.min(this.rows - 1, row + reach);
    for (let r = Math.max(0, row - reach); r <= down; r++) {
      for (let c = Math.max(0, column - reach); c <= to; c++) {
        let i = this.last[r * this.columns + c];
        while (i >= 0) {
          visit(i);
          i = this.before[i];
        }
      }
    }
  }
}
