import { calm, colours, isDark } from "../lib/theme";
import {
  approach,
  type Camera,
  closeUp,
  frontOf,
  overview,
  type Point,
  pan,
  project,
  still,
  uncover,
  unproject,
  type View,
  within,
  zoom,
} from "./camera";
import { FRONT_ROW, type Hall, type Polar, ROW_PITCH, type Wedge } from "./hall";
import { Stalls } from "./Stalls";
import type { SeatState, Seats } from "./seats";

const COLOURS = [
  "free",
  "free-back",
  "held",
  "sold",
  "sold-seat",
  "you",
  "you-ring",
  "behind",
  "ink",
  "muted",
  "paint",
  "pool",
  "rim",
] as const;
type Colour = (typeof COLOURS)[number];

const COLOUR_OF: Record<SeatState, Colour> = { F: "free", H: "held", S: "sold" };
const SPARK_MS = 700;
/** More changes than this at once are a new snapshot, not something to watch. */
const MOST_SPARKS = 400;
/** The light that shows the hall for the first time grows out of the stage. */
const REVEAL_MS = 900;
/** The light on a seat of the visitor comes, and goes. */
const LIGHT_MS = 320;
const DARK_MS = 160;

/** While a section is open, the others are only there to show where it is. */
const FAINT = 0.28;
/** With fewer px for a seat, there is no room for row numbers. */
const NUMBERED = 9;
/** Half of the light around a seat, as a part of the distance between seats and at least in px. */
const LIGHT = 0.54;
const LEAST_LIGHT = 11;
/** How far the floor of an open section is lit beside its seats, in radians. */
const BESIDE = 0.026;

const density = () => Math.min(3, window.devicePixelRatio || 1);

/** A little too far, and back. */
const swing = (t: number) => 1 + 2.4 * (t - 1) ** 3 + 1.4 * (t - 1) ** 2;

/**
 * Draws the hall on 3 canvases: the floor, the seats, which are redrawn when the camera moves, and
 * above them whatever lives. It works only while something moves.
 */
export class Scene {
  /** What is drawn now, and what it will be when everything has moved. */
  private view: View = { width: 0, height: 0, top: 0, right: 0, bottom: 0 };
  private goal: View = this.view;
  private camera: Camera = { angle: Math.PI / 2, radius: 1, scale: 1 };
  private target: Camera = this.camera;
  private section: { wedge: Wedge; seat: number | null; smallest: number } | null = null;
  private hovered: Wedge | null = null;
  private readonly strength = new Map<Wedge, number>();
  private readonly lights = new Map<Wedge, number>();
  /** The visitor has moved the map, so a new size must not move it back. */
  private steered = false;
  private palette: Record<Colour, string>;
  private stalls: Stalls;
  private dark: boolean;
  private readonly spots: Polar[];
  private readonly sparks = new Map<number, { since: number; state: SeatState }>();
  /** The seats in the light: chosen, held by this visitor, or bought. */
  private readonly lit = new Map<number, { since: number; leaving: boolean }>();
  private readonly sat = new Map<number, number>();
  private own: ReadonlySet<number> = new Set();
  private pointed: number | null = null;
  private revealed: number | null = null;
  private running = 0;
  private last = 0;
  private readonly stopListening: () => void;

  constructor(
    private readonly hall: Hall,
    private readonly seats: Seats,
    private readonly layers: {
      floor: HTMLCanvasElement;
      seats: HTMLCanvasElement;
      live: HTMLCanvasElement;
    },
    private readonly onMoved: (camera: Camera, view: View, opened: Wedge | null) => void,
  ) {
    this.palette = colours(layers.floor, COLOURS);
    this.dark = isDark(layers.floor);
    this.stalls = new Stalls(this.palette, this.dark);
    this.spots = Array.from({ length: hall.seats + 1 }, (_, seat) => hall.polar(Math.max(1, seat)));
    this.stopListening = seats.onChange((changed, first) => this.changed(changed, first));
  }

  stop() {
    this.stopListening();
    cancelAnimationFrame(this.running);
  }

  resize(width: number, height: number) {
    const resting = this.camera === this.target;
    this.view = { ...this.view, width, height };
    this.goal = { ...this.goal, width, height };
    for (const canvas of Object.values(this.layers)) {
      canvas.width = Math.round(width * density());
      canvas.height = Math.round(height * density());
    }
    this.aim();
    if (resting) this.camera = this.target;
    this.drawHall();
    this.wake();
  }

  cover(covered: Pick<View, "top" | "right" | "bottom">) {
    this.goal = { ...this.goal, ...covered };
    if (this.steered || (this.running === 0 && this.view.width === 0)) {
      // Whoever has moved the map is looking at a seat, and that seat stays where it is.
      this.camera = still(this.camera, this.view, this.goal);
      this.view = this.goal;
    }
    this.aim();
    this.wake();
  }

  /** At once, because the new colours are photographed for the change of the lights. */
  repaint() {
    this.palette = colours(this.layers.floor, COLOURS);
    this.dark = isDark(this.layers.floor);
    this.stalls = new Stalls(this.palette, this.dark);
    this.drawHall();
    this.drawLive(performance.now());
  }

  mark(chosen: ReadonlySet<number>, own: ReadonlySet<number>) {
    const now = performance.now();
    for (const seat of [...chosen, ...own]) {
      if (this.lit.get(seat)?.leaving !== false) this.lit.set(seat, { since: now, leaving: false });
      if (own.has(seat) && !this.own.has(seat)) this.sat.set(seat, now);
    }
    for (const [seat, { leaving }] of this.lit) {
      if (leaving || chosen.has(seat) || own.has(seat)) continue;
      this.lit.set(seat, { since: now, leaving: true });
    }
    this.own = own;
    this.wake();
  }

  point(seat: number | null) {
    this.pointed = seat;
    this.wake();
  }

  /** Lights the floor of a section that would open now. */
  hover(wedge: Wedge | null) {
    if (this.hovered === wedge) return;
    this.hovered = wedge;
    this.wake();
  }

  openSection(wedge: Wedge, seat: number | null, smallest: number) {
    this.section = { wedge, seat, smallest };
    this.hovered = null;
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

  /** The upper end of a seat and the light around it, when the camera has arrived. */
  above(seat: number): Point {
    const { x, y } = project(this.spots[seat], this.target, this.goal);
    return { x, y: y - Math.max(LEAST_LIGHT, this.target.scale * LIGHT) };
  }

  seatAt(point: Point): number | null {
    return this.hall.seatAt(unproject(point, this.camera, this.view));
  }

  wedgeAt(point: Point): Wedge | undefined {
    const { angle, radius } = unproject(point, this.camera, this.view);
    const front = FRONT_ROW - frontOf(this.camera.scale) / this.camera.scale;
    if (radius < front || radius > this.hall.radius + 4) return undefined;
    return this.hall.towards(angle);
  }

  private steer(camera: Camera) {
    this.camera = camera;
    this.target = camera;
    this.steered = true;
    if (this.section) this.section.wedge = this.hall.towards(camera.angle);
    this.drawHall();
    this.wake();
  }

  private aim() {
    const { goal } = this;
    if (goal.width === 0) return;
    if (this.steered) {
      this.target = within(this.camera, goal, this.hall);
    } else if (this.section) {
      const { wedge, seat, smallest } = this.section;
      const front = { angle: (wedge.left + wedge.right) / 2, radius: FRONT_ROW };
      this.target = closeUp(wedge, seat === null ? front : this.spots[seat], goal, smallest);
    } else {
      this.target = overview(this.hall, goal);
    }
    if (calm()) {
      this.camera = this.target;
      this.view = goal;
      this.drawHall();
    }
  }

  private changed(changed: number[], first: boolean) {
    if (first && !calm()) this.revealed = performance.now();
    if (first || changed.length > MOST_SPARKS) {
      this.drawSeats();
      this.wake();
      return;
    }
    const context = this.context(this.layers.seats);
    const now = performance.now();
    for (const seat of changed) {
      context.globalAlpha = this.strengthOf(this.hall.place(seat).section as Wedge);
      this.drawSeat(context, seat, true);
      if (this.own.has(seat)) continue;
      this.sparks.set(seat, { since: now, state: this.seats.state(seat) ?? "F" });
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
    const moving = this.camera !== this.target || this.view !== this.goal;
    if (moving) {
      this.camera = approach(this.camera, this.target, seconds);
      this.view = uncover(this.view, this.goal, seconds);
    }
    const fading = this.fade(this.strength, 1, seconds, (wedge) =>
      !this.section || this.section.wedge === wedge ? 1 : FAINT,
    );
    const lighting = this.fade(this.lights, 0, seconds, (wedge) =>
      wedge === (this.section?.wedge ?? this.hovered) ? 1 : 0,
    );
    if (moving || lighting) this.drawFloor();
    const revealing = this.revealed !== null;
    if (moving || fading || revealing) this.drawSeats();
    const living = this.drawLive(now);
    if (moving || fading || lighting || revealing || living) this.wake();
    this.last = now;
  }

  private readonly strengthOf = (wedge: Wedge) => this.strength.get(wedge) ?? 1;

  /** Moves a value of every section towards its goal. True while one of them is on the way. */
  private fade(
    values: Map<Wedge, number>,
    start: number,
    seconds: number,
    goalOf: (wedge: Wedge) => number,
  ): boolean {
    let fading = false;
    for (const wedge of this.hall.wedges) {
      const goal = goalOf(wedge);
      const now = values.get(wedge) ?? start;
      if (now === goal) continue;
      const next = now + (goal - now) * (1 - Math.exp(-seconds * 10));
      values.set(wedge, calm() || Math.abs(next - goal) < 0.01 ? goal : next);
      fading = true;
    }
    return fading;
  }

  private context(canvas: HTMLCanvasElement): CanvasRenderingContext2D {
    const context = canvas.getContext("2d");
    if (!context) throw new Error("No 2d canvas");
    return context;
  }

  private cleared(canvas: HTMLCanvasElement): CanvasRenderingContext2D {
    const context = this.context(canvas);
    context.resetTransform();
    context.clearRect(0, 0, canvas.width, canvas.height);
    context.scale(density(), density());
    return context;
  }

  private drawHall() {
    this.drawFloor();
    this.drawSeats();
  }

  /** The stage in its light, and the floor under the section that is open. */
  private drawFloor() {
    const context = this.cleared(this.layers.floor);
    const { angle, scale } = this.camera;
    const { x, y } = project({ angle, radius: 0 }, this.camera, this.view);
    const turned = (at: number) => angle - at - Math.PI / 2;
    context.fillStyle = this.palette.paint;
    for (const wedge of this.hall.wedges) {
      context.globalAlpha = this.lights.get(wedge) ?? 0;
      if (context.globalAlpha === 0) continue;
      const [from, to] = [turned(wedge.left + BESIDE), turned(wedge.right - BESIDE)];
      const back = FRONT_ROW + wedge.rows * ROW_PITCH;
      context.beginPath();
      context.arc(x, y, (back + 0.5) * scale, from, to);
      context.arc(x, y, (FRONT_ROW - 0.4) * scale, to, from, true);
      context.fill();
    }
    context.globalAlpha = 1;
    context.fillStyle = this.palette.pool;
    context.beginPath();
    context.arc(x, y, FRONT_ROW * scale - frontOf(scale), 0, 2 * Math.PI);
    context.fill();
    if (this.dark) return;
    context.strokeStyle = this.palette.rim;
    context.lineWidth = 3;
    context.stroke();
  }

  private drawSeats() {
    this.onMoved(this.camera, this.view, this.opened());
    const context = this.cleared(this.layers.seats);
    context.save();
    this.reveal(context);
    for (const wedge of this.hall.wedges) {
      context.globalAlpha = this.strengthOf(wedge);
      const end = wedge.firstSeat + wedge.rows * wedge.cols;
      for (let seat = wedge.firstSeat; seat < end; seat++) this.drawSeat(context, seat, false);
    }
    const opened = this.opened();
    if (opened && this.camera.scale >= NUMBERED) this.drawRowNumbers(context, opened);
    context.restore();
  }

  private reveal(context: CanvasRenderingContext2D) {
    if (this.revealed === null) return;
    const age = Math.max(0, performance.now() - this.revealed) / REVEAL_MS;
    if (age >= 1) {
      this.revealed = null;
      return;
    }
    const { angle, scale } = this.camera;
    const { x, y } = project({ angle, radius: 0 }, this.camera, this.view);
    const shown = 1 - (1 - age) ** 2;
    context.beginPath();
    context.arc(x, y, (FRONT_ROW + shown * (this.hall.radius - FRONT_ROW)) * scale, 0, 2 * Math.PI);
    context.clip();
  }

  private drawSeat(context: CanvasRenderingContext2D, seat: number, clear: boolean) {
    if (!this.stand(context, seat)) return;
    const { scale } = this.camera;
    if (clear) context.clearRect(-0.43 * scale, -0.6 * scale, 0.86 * scale, 1.08 * scale);
    const state = this.seats.state(seat) ?? "F";
    this.stalls.draw(context, state, seat, scale, density());
  }

  private drawRowNumbers(context: CanvasRenderingContext2D, wedge: Wedge) {
    const { scale } = this.camera;
    const size = Math.min(15, Math.max(11, scale * 0.75));
    // On the way to a section they would only be a smear.
    context.globalAlpha = Math.min(1, Math.max(0, (scale / this.target.scale - 0.8) / 0.18));
    context.fillStyle = this.palette.muted;
    context.font = `500 ${size}px "Special Gothic"`;
    context.textAlign = "center";
    context.textBaseline = "middle";
    for (let row = 1; row <= wedge.rows; row++) {
      const radius = FRONT_ROW + (row - 0.5) * ROW_PITCH;
      const beside = (size * 0.8 + 5) / scale / radius;
      for (const angle of [wedge.left + beside, wedge.right - beside]) {
        const at = project({ angle, radius }, this.camera, this.view);
        context.setTransform(density(), 0, 0, density(), at.x * density(), at.y * density());
        context.fillText(String(row), 0, 0);
      }
    }
  }

  /** True while something on it still moves. */
  private drawLive(now: number): boolean {
    const context = this.cleared(this.layers.live);
    const lighting = this.drawMine(context, now);
    for (const [seat, { since, state }] of this.sparks) {
      const age = Math.max(0, now - since) / SPARK_MS;
      if (age >= 1 || calm()) this.sparks.delete(seat);
      else if (this.stand(context, seat)) this.drawSpark(context, seat, age, state);
    }
    if (this.pointed !== null && this.stand(context, this.pointed)) {
      this.circle(context, Math.max(LEAST_LIGHT, this.camera.scale * 0.6), 2.5, this.palette.ink);
    }
    return lighting || this.sparks.size > 0;
  }

  /** The seats of the visitor stand in a light of their own, neighbours in one. */
  private drawMine(context: CanvasRenderingContext2D, now: number): boolean {
    const { scale } = this.camera;
    const reach = Math.max(LEAST_LIGHT, scale * LIGHT);
    let changing = false;
    const lit = [...this.lit]
      .sort(([a], [b]) => a - b)
      .flatMap(([seat, { since, leaving }]) => {
        const age = calm() ? 1 : Math.max(0, now - since) / (leaving ? DARK_MS : LIGHT_MS);
        if (age < 1) changing = true;
        else if (leaving) this.lit.delete(seat);
        const grown = leaving ? 1 - Math.min(1, age) : age < 1 ? swing(age) : 1;
        return grown > 0
          ? [{ seat, grown, at: project(this.spots[seat], this.camera, this.view) }]
          : [];
      });
    for (const [colour, wider] of [
      [this.palette["you-ring"], 3],
      [this.palette.you, 0],
    ] as const) {
      context.fillStyle = colour;
      context.strokeStyle = colour;
      lit.forEach(({ seat, grown, at }, i) => {
        context.beginPath();
        context.arc(at.x, at.y, reach * grown + wider, 0, 2 * Math.PI);
        context.fill();
        const next = lit[i + 1];
        if (next?.seat !== seat + 1 || this.spots[seat].radius !== this.spots[next.seat].radius)
          return;
        context.lineWidth = 2 * (reach * Math.min(grown, next.grown) + wider);
        context.beginPath();
        context.moveTo(at.x, at.y);
        context.lineTo(next.at.x, next.at.y);
        context.stroke();
      });
    }
    for (const { seat } of lit) {
      if (!this.stand(context, seat)) continue;
      const landed = Math.min(1, (now - (this.sat.get(seat) ?? 0)) / LIGHT_MS);
      if (landed < 1 && !calm()) changing = true;
      const size = Math.max(9, scale) * (calm() ? 1 : 1 + 0.5 * (1 - landed) ** 3);
      this.stalls.draw(context, this.own.has(seat) ? "you" : "chosen", seat, size, density());
    }
    return changing;
  }

  /** Somebody comes down from above onto the seat, and a circle spreads. */
  private drawSpark(
    context: CanvasRenderingContext2D,
    seat: number,
    age: number,
    state: SeatState,
  ) {
    const { scale } = this.camera;
    const grown = 1 - (1 - age) ** 3;
    if (scale >= NUMBERED && age < 0.5 && !this.lit.has(seat)) {
      this.stalls.draw(context, state, seat, scale * (1 + 0.6 * (1 - 2 * age) ** 3), density());
    }
    context.globalAlpha = 1 - age;
    const colour = this.palette[state === "H" ? "ink" : COLOUR_OF[state]];
    this.circle(context, scale * (0.5 + grown * (scale < NUMBERED ? 1.6 : 0.6)), 2, colour);
    context.globalAlpha = 1;
  }

  /** Moves the origin to a seat and turns it towards the stage. False if it is out of sight. */
  private stand(context: CanvasRenderingContext2D, seat: number): boolean {
    const at = project(this.spots[seat], this.camera, this.view);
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

  private circle(context: CanvasRenderingContext2D, radius: number, width: number, colour: string) {
    context.strokeStyle = colour;
    context.lineWidth = width;
    context.beginPath();
    context.arc(0, 0, radius, 0, 2 * Math.PI);
    context.stroke();
  }
}
