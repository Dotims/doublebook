import { Grid, type Spot } from "./formation.ts";

/** Somebody on the floor. Places are in px, angles in radians, clockwise from the right. */
export interface Walker extends Spot {
  vx: number;
  vy: number;
  face: number;
  head: number;
  /** Where in a step the legs are, and how far they reach out. */
  gait: number;
  stride: number;
  /** Which of the figures this is, and how large. */
  figure: number;
  scale: number;
  goal: Spot;
  /** The highest speed, in halves of the shoulders a second. */
  pace: number;
  /** Where to look after arriving. */
  rest: number;
  /** Nobody pushes those who sit. */
  seated: boolean;
}

export const newcomer = (from: Spot, goal: Spot, figure: number): Walker => ({
  ...from,
  vx: 0,
  vy: 0,
  face: 0,
  head: 0,
  gait: 0,
  stride: 0,
  figure,
  scale: 1,
  goal,
  pace: 40,
  rest: 0,
  seated: false,
});

/** Closer than this, people push each other aside. */
const ROOM = 1.75;

/** The shortest way from one direction to another. */
export function turned(from: number, to: number): number {
  const turn = (to - from) % (2 * Math.PI);
  if (turn > Math.PI) return turn - 2 * Math.PI;
  return turn < -Math.PI ? turn + 2 * Math.PI : turn;
}

/** Math.hypot is many times slower, and this runs for everybody in every frame. */
const length = (x: number, y: number) => Math.sqrt(x * x + y * y);

/** True while somebody is on the way. If the ways do not cross, nobody has to be pushed aside. */
export function walk(walkers: Walker[], seconds: number, size: number, crowded = true): boolean {
  // In a crowd a step too far looks right. On the scale it would lead over the line.
  const steer = 1 - Math.exp(-seconds * (crowded ? 7 : 20));
  const turn = 1 - Math.exp(-seconds * 9);
  let moving = false;
  for (const who of walkers) {
    const [dx, dy] = [who.goal.x - who.x, who.goal.y - who.y];
    const left = length(dx, dy);
    const wanted = left < 0.5 ? 0 : Math.min(who.pace * size, left * 5);
    who.vx += ((left ? dx / left : 0) * wanted - who.vx) * steer;
    who.vy += ((left ? dy / left : 0) * wanted - who.vy) * steer;
    who.x += who.vx * seconds;
    who.y += who.vy * seconds;
    const speed = length(who.vx, who.vy);
    who.stride += (Math.min(1, speed / (size * 9)) - who.stride) * (1 - Math.exp(-seconds * 10));
    who.gait += seconds * (4 + Math.min(17, (speed / size) * 0.42));
    const way = !who.seated && speed > size * 1.6 ? Math.atan2(who.vy, who.vx) : who.rest;
    who.face += turned(who.face, way) * turn;
    if (left >= 0.5 || speed > 1 || Math.abs(turned(who.face, way)) > 0.02) moving = true;
  }
  if (moving && crowded) keepApart(walkers, size * ROOM);
  return moving;
}

/** Only those who walk give way, so nobody leaves a place in the letters. */
function keepApart(walkers: Walker[], room: number) {
  const near = new Grid(walkers, room);
  walkers.forEach((who, i) => {
    if (who.seated || who.stride < 0.12) return;
    near.around(who.x, who.y, (k) => {
      const other = walkers[k];
      if (k === i || other.seated) return;
      const [dx, dy] = [who.x - other.x, who.y - other.y];
      const apart = length(dx, dy) || 0.01;
      if (apart >= room) return;
      const push = ((room - apart) / apart) * 0.35;
      who.x += dx * push;
      who.y += dy * push;
    });
  });
}

/** Sends the closest person to every place. Returns those who are left without one. */
export function assign(walkers: Walker[], spots: Spot[]): { without: Walker[]; open: Spot[] } {
  const waiting = new Set(walkers);
  const open: Spot[] = [];
  for (const spot of spots) {
    let closest: Walker | null = null;
    let least = Number.POSITIVE_INFINITY;
    for (const who of waiting) {
      const off = (who.x - spot.x) ** 2 + (who.y - spot.y) ** 2;
      if (off < least) [closest, least] = [who, off];
    }
    if (!closest) {
      open.push(spot);
      continue;
    }
    waiting.delete(closest);
    closest.goal = spot;
  }
  return { without: [...waiting], open };
}

/** Places in front of a circle, row behind row, the closest ones first. */
export function crescent(
  people: number,
  middle: Spot,
  radius: number,
  size: number,
  to: number,
  free: (spot: Spot) => boolean = () => true,
) {
  const spots: (Spot & { angle: number })[] = [];
  const wide = Math.PI * 0.72;
  for (let row = 0; spots.length < people && row < 200; row++) {
    const reach = radius + size * (1.9 + row * 2.2);
    const places = Math.floor((2 * wide * reach) / (size * 2.3));
    for (let i = 0; i < places && spots.length < people; i++) {
      // From the middle outwards: 0, 1, -1, 2, -2.
      const k = i % 2 === 0 ? i / 2 : -(i + 1) / 2;
      const angle = to + ((k + (row % 2) / 2) / places) * 2 * wide;
      const spot = { x: middle.x + Math.cos(angle) * reach, y: middle.y + Math.sin(angle) * reach };
      if (free(spot)) spots.push({ ...spot, angle });
    }
  }
  return spots;
}

/** A line of people that winds around the middle, because a straight one would not fit. */
export function queue(people: number, middle: Spot, from: number, size: number, to: number) {
  const spots: Spot[] = [];
  let [angle, reach] = [to, from];
  for (let i = 0; i < people; i++) {
    spots.push({ x: middle.x + Math.cos(angle) * reach, y: middle.y + Math.sin(angle) * reach });
    const step = (size * 2.5) / reach;
    angle += step;
    reach += (step / (2 * Math.PI)) * size * 2.6;
  }
  return spots;
}
