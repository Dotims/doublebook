import { type Box, random, type Spot } from "./formation.ts";
import { newcomer, type Walker, walk } from "./walk.ts";

export interface Guest extends Spot {
  /** When this person comes in, in ms since the start of the race. */
  at: number;
  /** The part of the floor where this person stands. */
  row: number;
  won: boolean;
}

export interface Plan {
  width: number;
  height: number;
  rows: Box[];
  guests: Guest[];
  /** Half of a person's shoulders. */
  size: number;
}

/** Without a race to follow, everybody comes in within so many seconds. */
const ENTRANCE = 1.5;

/** People who come in one after another and walk to their places. */
export class Arrivals {
  readonly walkers: Walker[];
  readonly inside: boolean[];
  readonly plan: Plan;
  private readonly last: number;
  private shown = 0;
  private until = 0;

  /** @param before the same people in a room of another size. Who has come by now keeps the place. */
  constructor(plan: Plan, figures: number, before?: Arrivals) {
    this.plan = plan;
    const rand = random(61);
    this.walkers = plan.guests.map(({ x, row }) => {
      const door = { x, y: plan.rows[row].y - plan.size * 3 };
      const who = newcomer(door, door, Math.floor(rand() * figures));
      return Object.assign(who, { gait: rand() * 6, face: Math.PI / 2, head: Math.PI / 2 });
    });
    this.inside = plan.guests.map(() => false);
    this.last = plan.guests.reduce((latest, { at }) => Math.max(latest, at), 0);
    if (!before) return;
    this.shown = before.shown;
    this.settle(before.until);
  }

  /** Puts everybody who has come until then in place at once. */
  settle(until: number) {
    this.letIn(until);
    this.walkers.forEach((who, i) => {
      if (!this.inside[i]) return;
      Object.assign(who, { x: who.goal.x, y: who.goal.y, face: who.rest, head: who.rest });
      who.seated = this.plan.guests[i].won;
    });
  }

  /** @param now the moment of the race, or infinity if there is none to follow */
  step(seconds: number, now: number): boolean {
    this.shown += (seconds / ENTRANCE) * this.last;
    this.letIn(Number.isFinite(now) ? now : this.shown);
    const { guests, size } = this.plan;
    // Whoever goes further down a column came earlier and walks faster. A push would mix them up.
    const moving = walk(this.walkers, seconds, size, false);
    this.walkers.forEach((who, i) => {
      who.head = who.face;
      const there = Math.hypot(who.goal.x - who.x, who.goal.y - who.y) < size;
      if (guests[i].won && this.inside[i] && there) who.seated = true;
    });
    return moving || this.inside.includes(false);
  }

  private letIn(until: number) {
    this.until = until;
    const { guests, size } = this.plan;
    guests.forEach(({ x, y, at }, i) => {
      if (this.inside[i] || at > until) return;
      this.inside[i] = true;
      const who = this.walkers[i];
      who.goal = { x, y };
      who.pace = Math.max(34, Math.hypot(x - who.x, y - who.y) / size / 0.8);
    });
  }
}
