import { FIGURES } from "./Cast.ts";
import { Floor } from "./Floor.ts";
import { type Box, Grid, random, type Spot } from "./formation.ts";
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

/** The winner is as large in every race, in px. */
const POOL = 44;
const CHAIR = 21;
const WINNER = 12.5;
/** Without a race to follow, everybody comes in within so many seconds. */
const ENTRANCE = 1.5;

/** The same people on a scale of time: a dot plot in which every dot walks to its place. */
export class Lineup extends Floor {
  private plan: Plan | null = null;
  private walkers: Walker[] = [];
  private inside: boolean[] = [];
  private now = Number.POSITIVE_INFINITY;
  private shown = 0;
  private marked: number | null = null;

  /** @param settled whether everybody is there already, because only the size has changed */
  layout(plan: Plan, settled: boolean) {
    this.plan = plan;
    this.fit(plan.width, plan.height);
    const rand = random(61);
    this.walkers = plan.guests.map(({ x, row }) => {
      const door = { x, y: plan.rows[row].y - plan.size * 3 };
      const who = newcomer(door, door, Math.floor(rand() * FIGURES));
      return Object.assign(who, { gait: rand() * 6, face: Math.PI / 2, head: Math.PI / 2 });
    });
    const winner = plan.guests.findIndex(({ won }) => won);
    if (winner >= 0) Object.assign(this.walkers[winner], { figure: 1, scale: WINNER / plan.size });
    this.inside = plan.guests.map(() => false);
    this.marked = null;
    if (settled || this.calm) {
      this.letIn(Number.POSITIVE_INFINITY);
      plan.guests.forEach((guest, i) => {
        const who = this.walkers[i];
        Object.assign(who, { x: who.goal.x, y: who.goal.y, face: who.rest, head: who.rest });
        who.seated = guest.won;
      });
    } else {
      this.shown = 0;
    }
    this.draw();
    this.wake();
  }

  /** The moment of the race to show. */
  clock(now: number) {
    this.now = now;
    this.wake();
  }

  /** Who stands there, or null. */
  at(spot: Spot): number | null {
    if (!this.plan) return null;
    const reach = this.plan.size * 3;
    const closest = new Grid(this.walkers, reach).closest(spot.x, spot.y);
    if (closest < 0) return null;
    const { x, y } = this.walkers[closest];
    return Math.hypot(x - spot.x, y - spot.y) < reach ? closest : null;
  }

  /** Where a guest stands. */
  standsAt(guest: number): Spot | undefined {
    return this.plan?.guests[guest];
  }

  mark(guest: number | null) {
    this.marked = guest;
    this.draw();
  }

  private letIn(until: number) {
    const { guests, size } = this.plan as Plan;
    guests.forEach(({ x, y, at, won }, i) => {
      if (this.inside[i] || at > until) return;
      this.inside[i] = true;
      const who = this.walkers[i];
      who.goal = { x: won ? x - CHAIR * 0.1 : x, y };
      who.pace = Math.max(34, Math.hypot(who.goal.x - who.x, y - who.y) / size / 0.8);
    });
  }

  protected step(seconds: number): boolean {
    if (!this.plan) return false;
    const { guests, size } = this.plan;
    const last = guests.reduce((latest, { at }) => Math.max(latest, at), 0);
    this.shown += (seconds / ENTRANCE) * last;
    this.letIn(Number.isFinite(this.now) ? this.now : this.shown);
    const moving = walk(this.walkers, seconds, size);
    this.walkers.forEach((who, i) => {
      who.head = who.face;
      if (
        guests[i].won &&
        this.inside[i] &&
        Math.hypot(who.goal.x - who.x, who.goal.y - who.y) < size
      ) {
        who.seated = true;
      }
    });
    return moving || this.inside.includes(false);
  }

  protected paint(context: CanvasRenderingContext2D) {
    if (!this.plan) return;
    const { guests, rows, size } = this.plan;
    rows.forEach((row, index) => {
      const here = this.walkers.filter((_, i) => guests[i].row === index && this.inside[i]);
      const winner = guests.find((guest) => guest.row === index && guest.won);
      const lamp = winner && { x: winner.x, y: winner.y, radius: POOL };
      const chair = { size: CHAIR, angle: 0 };
      if (lamp) this.drawPool(context, lamp);
      context.save();
      context.beginPath();
      context.rect(row.x - size * 6, row.y, row.width + size * 12, row.height + size * 4);
      context.clip();
      const { marked } = this;
      if (marked !== null && guests[marked]?.row === index) this.drawMark(context, marked);
      if (lamp || !this.dark) this.drawShadows(context, here, size, lamp, chair);
      if (lamp) this.drawChair(context, lamp, chair.angle, chair.size);
      this.drawPeople(context, here, size);
      context.restore();
    });
  }

  private drawMark(context: CanvasRenderingContext2D, guest: number) {
    const { size } = this.plan as Plan;
    const { x, y } = this.walkers[guest];
    context.beginPath();
    context.arc(x, y, size * 2.1, 0, 2 * Math.PI);
    context.fillStyle = this.inks.pool;
    context.fill();
    context.strokeStyle = this.inks.ink;
    context.lineWidth = 2.5;
    context.stroke();
  }
}
