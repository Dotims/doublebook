import { calm, colours } from "../lib/theme";
import {
  approach,
  type Camera,
  closeUp,
  overview,
  type Point,
  pan,
  project,
  still,
  unproject,
  type View,
  within,
  zoom,
} from "./camera";
import { FRONT_ROW, type Hall, ROW_PITCH, type Wedge } from "./hall";
import type { SeatState, Seats } from "./seats";

const COLOURS = ["free", "held", "sold", "you", "on-you", "ink", "muted"] as const;
type Colour = (typeof COLOURS)[number];

const COLOUR_OF: Record<SeatState, Colour> = { F: "free", H: "held", S: "sold" };
const SPARK_MS = 700;
/** More changes than this at once are a new snapshot, not something to watch. */
const MOST_SPARKS = 400;

/** Seats in the front row are 0.86 apart, so anything wider touches the neighbour. */
const SEAT = 0.8;
const SEAT_AREA = 0.86;
/** Colour is never the only difference: a sold seat is smaller, and yours has a dot. */
const SOLD_SEAT = 0.6;
const DOT = 0.16;
/** On a phone the whole hall leaves 2 px for a seat, and a smaller one would vanish. */
const TINY = 4;

/** While a section is open, the others are only there to show where it is. */
const FAINT = 0.3;
/** With fewer px for a seat, there is no room for row numbers and dots. */
const NUMBERED = 9;

const density = () => Math.min(3, window.devicePixelRatio || 1);

/**
 * Draws the hall on 2 canvases: the seats, redrawn when the camera moves, and above them whatever
 * lives. It works only while the camera moves or a spark is glowing.
 */
export class Scene {
  private view: View = { width: 0, height: 0, top: 0, right: 0, bottom: 0 };
  private camera: Camera = { angle: Math.PI / 2, radius: 1, scale: 1 };
  private target: Camera = this.camera;
  private section: { wedge: Wedge; seat: number | null; smallest: number } | null = null;
  private readonly strength = new Map<Wedge, number>();
  /** The visitor has moved the map, so a new size must not move it back. */
  private steered = false;
  private palette: Record<Colour, string>;
  private readonly sparks = new Map<number, { since: number; colour: Colour }>();
  private chosen: ReadonlySet<number> = new Set();
  private own: ReadonlySet<number> = new Set();
  private pointed: number | null = null;
  private running = 0;
  private last = 0;
  private readonly stopListening: () => void;

  constructor(
    private readonly hall: Hall,
    private readonly seats: Seats,
    private readonly below: HTMLCanvasElement,
    private readonly above: HTMLCanvasElement,
    private readonly onMoved: (camera: Camera, view: View, opened: Wedge | null) => void,
  ) {
    this.palette = colours(below, COLOURS);
    this.stopListening = seats.onChange((changed, first) => this.changed(changed, first));
  }

  stop() {
    this.stopListening();
    cancelAnimationFrame(this.running);
  }

  resize(width: number, height: number) {
    const resting = this.camera === this.target;
    this.view = { ...this.view, width, height };
    for (const canvas of [this.below, this.above]) {
      canvas.width = Math.round(width * density());
      canvas.height = Math.round(height * density());
    }
    this.aim();
    if (resting) this.camera = this.target;
    this.drawSeats();
    this.wake();
  }

  cover(covered: Pick<View, "top" | "right" | "bottom">) {
    const before = this.view;
    this.view = { ...before, ...covered };
    this.camera = still(this.camera, before, this.view);
    this.aim();
    this.wake();
  }

  repaint() {
    this.palette = colours(this.below, COLOURS);
    this.drawSeats();
    this.wake();
  }

  mark(chosen: ReadonlySet<number>, own: ReadonlySet<number>) {
    const now = performance.now();
    for (const seat of [...chosen, ...own]) {
      if (this.chosen.has(seat) || this.own.has(seat)) continue;
      this.sparks.set(seat, { since: now, colour: "you" });
    }
    this.chosen = chosen;
    this.own = own;
    this.wake();
  }

  point(seat: number | null) {
    this.pointed = seat;
    this.wake();
  }

  openSection(wedge: Wedge, seat: number | null, smallest: number) {
    this.section = { wedge, seat, smallest };
    this.steered = false;
    this.aim();
    this.wake();
  }

  showAll() {
    this.section = null;
    this.steered = false;
    this.aim();
    this.wake();
  }

  /** The section the visitor is choosing from. It changes when the map is dragged further. */
  opened(): Wedge | null {
    return this.section?.wedge ?? null;
  }

  drag(dx: number, dy: number) {
    this.steer(pan(this.camera, dx, dy, this.view, this.hall));
  }

  pinch(ratio: number) {
    this.steer(zoom(this.camera, ratio, this.view, this.hall));
  }

  /** Where a seat will be when the camera has arrived. */
  where(seat: number): Point {
    return project(this.hall.polar(seat), this.target, this.view);
  }

  seatAt(point: Point): number | null {
    return this.hall.seatAt(unproject(point, this.camera, this.view));
  }

  wedgeAt(point: Point): Wedge | undefined {
    const { angle, radius } = unproject(point, this.camera, this.view);
    if (radius < FRONT_ROW - 8 || radius > this.hall.radius + 4) return undefined;
    return this.hall.towards(angle);
  }

  private steer(camera: Camera) {
    this.camera = camera;
    this.target = camera;
    this.steered = true;
    if (this.section) this.section.wedge = this.hall.towards(camera.angle);
    this.drawSeats();
    this.wake();
  }

  private aim() {
    if (this.view.width === 0) return;
    if (this.steered) {
      this.target = within(this.camera, this.view, this.hall);
    } else if (this.section) {
      const { wedge, seat, smallest } = this.section;
      const middle = { angle: (wedge.left + wedge.right) / 2, radius: FRONT_ROW + 9 };
      const around = seat === null ? middle : this.hall.polar(seat);
      this.target = closeUp(wedge, around, this.view, smallest);
    } else {
      this.target = overview(this.hall, this.view);
    }
    if (calm()) {
      this.camera = this.target;
      this.drawSeats();
    }
  }

  private changed(changed: number[], first: boolean) {
    if (first || changed.length > MOST_SPARKS) {
      this.drawSeats();
      this.wake();
      return;
    }
    const context = this.context(this.below);
    const now = performance.now();
    for (const seat of changed) {
      context.globalAlpha = this.strengthOf(this.hall.place(seat).section as Wedge);
      this.drawSeat(context, seat, true);
      if (this.own.has(seat)) continue;
      this.sparks.set(seat, { since: now, colour: COLOUR_OF[this.seats.state(seat) ?? "F"] });
    }
    this.wake();
  }

  private wake() {
    if (this.running) return;
    this.last = performance.now();
    this.running = requestAnimationFrame((now) => this.frame(now));
  }

  private frame(now: number) {
    this.running = 0;
    const seconds = Math.min(0.05, Math.max(0, now - this.last) / 1000);
    const moving = this.camera !== this.target;
    if (moving) this.camera = approach(this.camera, this.target, seconds);
    const fading = this.fade(seconds);
    if (moving || fading) this.drawSeats();
    this.drawLive(now);
    if (this.camera !== this.target || fading || this.sparks.size > 0) this.wake();
    this.last = now;
  }

  private readonly strengthOf = (wedge: Wedge) => this.strength.get(wedge) ?? 1;

  /** True while a section is still fading in or out. */
  private fade(seconds: number): boolean {
    let fading = false;
    for (const wedge of this.hall.wedges) {
      const goal = !this.section || this.section.wedge === wedge ? 1 : FAINT;
      const now = this.strengthOf(wedge);
      if (now === goal) continue;
      const next = now + (goal - now) * (1 - Math.exp(-seconds * 9));
      this.strength.set(wedge, calm() || Math.abs(next - goal) < 0.01 ? goal : next);
      fading = true;
    }
    return fading;
  }

  private context(canvas: HTMLCanvasElement): CanvasRenderingContext2D {
    const context = canvas.getContext("2d");
    if (!context) throw new Error("No 2d canvas");
    return context;
  }

  private drawSeats() {
    this.onMoved(this.camera, this.view, this.opened());
    const context = this.context(this.below);
    context.resetTransform();
    context.clearRect(0, 0, this.below.width, this.below.height);
    for (const wedge of this.hall.wedges) {
      context.globalAlpha = this.strengthOf(wedge);
      const end = wedge.firstSeat + wedge.rows * wedge.cols;
      for (let seat = wedge.firstSeat; seat < end; seat++) this.drawSeat(context, seat, false);
    }
    const opened = this.opened();
    if (opened && this.camera.scale >= NUMBERED) this.drawRowNumbers(context, opened);
    context.globalAlpha = 1;
  }

  private drawSeat(context: CanvasRenderingContext2D, seat: number, clear: boolean) {
    if (!this.stand(context, seat)) return;
    const { scale } = this.camera;
    const half = (scale * SEAT_AREA) / 2;
    if (clear) context.clearRect(-half, -half, 2 * half, 2 * half);
    const state = this.seats.state(seat) ?? "F";
    const part = state === "S" && scale > TINY ? SOLD_SEAT : SEAT;
    this.shape(context, part, this.palette[COLOUR_OF[state]]);
  }

  private drawRowNumbers(context: CanvasRenderingContext2D, wedge: Wedge) {
    const { scale } = this.camera;
    const size = Math.min(14, Math.max(11, scale * 0.75));
    context.globalAlpha = (this.strengthOf(wedge) - FAINT) / (1 - FAINT);
    context.fillStyle = this.palette.muted;
    context.font = `550 ${size * density()}px "Archivo Variable"`;
    context.textAlign = "center";
    context.textBaseline = "middle";
    for (let row = 1; row <= wedge.rows; row++) {
      const radius = FRONT_ROW + (row - 0.5) * ROW_PITCH;
      const beside = (size * 0.8 + 5) / scale / radius;
      for (const angle of [wedge.left + beside, wedge.right - beside]) {
        const at = project({ angle, radius }, this.camera, this.view);
        context.setTransform(1, 0, 0, 1, at.x * density(), at.y * density());
        context.fillText(String(row), 0, 0);
      }
    }
  }

  private drawLive(now: number) {
    const context = this.context(this.above);
    context.resetTransform();
    context.clearRect(0, 0, this.above.width, this.above.height);
    for (const seat of [...this.own, ...this.chosen]) {
      if (!this.stand(context, seat)) continue;
      const small = this.camera.scale < NUMBERED;
      this.shape(context, small ? 1 : SEAT_AREA, this.palette.you);
      if (small) continue;
      context.fillStyle = this.palette["on-you"];
      context.beginPath();
      context.arc(0, 0, this.camera.scale * DOT, 0, 2 * Math.PI);
      context.fill();
    }
    for (const [seat, spark] of this.sparks) {
      const age = Math.max(0, now - spark.since) / SPARK_MS;
      if (age >= 1 || calm()) this.sparks.delete(seat);
      else if (this.stand(context, seat)) this.drawSpark(context, age, this.palette[spark.colour]);
    }
    if (this.pointed !== null && this.stand(context, this.pointed)) {
      this.outline(context, Math.max(11, this.camera.scale * 1.2), 2.5, this.palette.ink);
    }
  }

  private drawSpark(context: CanvasRenderingContext2D, age: number, colour: string) {
    const { scale } = this.camera;
    const grown = 1 - (1 - age) ** 3;
    context.globalAlpha = 1 - age;
    const size = scale * (1 + grown * (scale < 9 ? 2.6 : 1.1));
    this.outline(context, size, Math.max(1.5, scale * 0.16), colour);
    context.globalAlpha = 1;
  }

  /** Moves the origin to a seat and turns it towards the stage. False if it is out of sight. */
  private stand(context: CanvasRenderingContext2D, seat: number): boolean {
    const at = project(this.hall.polar(seat), this.camera, this.view);
    const margin = this.camera.scale * 2;
    const inSight =
      at.x > -margin &&
      at.y > -margin &&
      at.x < this.view.width + margin &&
      at.y < this.view.height + margin;
    if (!inSight) return false;
    const [cos, sin, d] = [Math.cos(at.turn), Math.sin(at.turn), density()];
    context.setTransform(cos * d, sin * d, -sin * d, cos * d, at.x * d, at.y * d);
    return true;
  }

  private shape(context: CanvasRenderingContext2D, part: number, colour: string) {
    const size = this.camera.scale * part;
    context.fillStyle = colour;
    if (size < 6) {
      context.fillRect(-size / 2, -size / 2, size, size);
      return;
    }
    context.beginPath();
    context.roundRect(-size / 2, -size / 2, size, size, size * 0.24);
    context.fill();
  }

  private outline(context: CanvasRenderingContext2D, size: number, width: number, colour: string) {
    context.strokeStyle = colour;
    context.lineWidth = width;
    context.beginPath();
    context.roundRect(-size / 2, -size / 2, size, size, size * 0.24);
    context.stroke();
  }
}
