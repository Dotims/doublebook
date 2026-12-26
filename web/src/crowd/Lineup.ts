import { Arrivals, type Plan } from "./arrivals.ts";
import { FIGURES } from "./Cast.ts";
import { Floor } from "./Floor.ts";
import { Grid, type Spot } from "./formation.ts";

/** The winner is as large in every race, in px. */
const POOL = 44;
const CHAIR = 21;
const WINNER = 12.5;

/** The same people on a scale of time: a dot plot in which every dot walks to its place. */
export class Lineup extends Floor {
  private plan: Plan | null = null;
  private people: Arrivals | null = null;
  private now = Number.POSITIVE_INFINITY;
  private marked: number | null = null;

  /** @param again whether these people are here already, and only the size has changed */
  layout(plan: Plan, again: boolean) {
    this.fit(plan.width, plan.height);
    const guests = plan.guests.map((guest) =>
      guest.won ? { ...guest, x: guest.x - CHAIR * 0.1 } : guest,
    );
    const before = again ? this.people : null;
    this.people = new Arrivals({ ...plan, guests }, FIGURES, before ?? undefined);
    this.plan = plan;
    const winner = guests.findIndex(({ won }) => won);
    if (winner >= 0) {
      Object.assign(this.people.walkers[winner], { figure: 1, scale: WINNER / plan.size });
    }
    if (this.calm) this.people.settle(Number.POSITIVE_INFINITY);
    this.marked = null;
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
    if (!this.plan || !this.people) return null;
    const { walkers } = this.people;
    const reach = this.plan.size * 3;
    const closest = new Grid(walkers, reach).closest(spot.x, spot.y);
    if (closest < 0) return null;
    const { x, y } = walkers[closest];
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

  protected step(seconds: number): boolean {
    return this.people?.step(seconds, this.now) ?? false;
  }

  protected paint(context: CanvasRenderingContext2D) {
    if (!this.plan || !this.people) return;
    const { guests, rows, size } = this.plan;
    const { walkers, inside } = this.people;
    rows.forEach((row, index) => {
      const here = walkers.filter((_, i) => guests[i].row === index && inside[i]);
      const winner = guests.find((guest) => guest.row === index && guest.won);
      const lamp = winner && { x: winner.x, y: winner.y, radius: POOL };
      const chair = { size: CHAIR, angle: 0 };
      if (lamp) this.drawPool(context, lamp);
      context.save();
      context.beginPath();
      context.rect(row.x - size * 6, row.y, row.width + size * 12, row.height + size * 4);
      context.clip();
      const { marked } = this;
      if (marked !== null && guests[marked]?.row === index) {
        this.drawMark(context, walkers[marked], size);
      }
      if (lamp || !this.dark) this.drawShadows(context, here, size, lamp, chair);
      if (lamp) this.drawChair(context, lamp, chair.angle, chair.size);
      this.drawPeople(context, here, size);
      context.restore();
    });
  }

  private drawMark(context: CanvasRenderingContext2D, { x, y }: Spot, size: number) {
    context.beginPath();
    context.arc(x, y, size * 2.1, 0, 2 * Math.PI);
    context.fillStyle = this.inks.pool;
    context.fill();
    context.strokeStyle = this.inks.ink;
    context.lineWidth = 2.5;
    context.stroke();
  }
}
