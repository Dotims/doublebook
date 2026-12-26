import { calm, colours, isDark } from "../lib/theme";
import { Cast } from "./Cast.ts";
import { DARK, LIGHT } from "./clothes.ts";
import { CHAIR } from "./figure.ts";
import type { Spot } from "./formation.ts";
import type { Walker } from "./walk.ts";

const INKS = ["ground", "paint", "pool", "rim", "shade", "seat", "seat-back", "ink"] as const;

/** A round pool of light on the floor. */
export interface Lamp extends Spot {
  radius: number;
}

/** The direction of all shadows as long as the house lights are up. */
const SUN = 0.62;
const SHADOW = { long: 3.5, wide: 5.2 };
/** In the light of a lamp the shadows get longer with the distance. */
const LAMP_SHADOW = { near: 1.5, far: 6, longest: 8 };
const CHAIR_SHAPES = CHAIR.map(({ ink, path }) => ({ ink, path: new Path2D(path) }));

/** A canvas that shows people on a floor from straight above and sleeps when nobody moves. */
export abstract class Floor {
  protected inks: Record<(typeof INKS)[number], string>;
  protected dark: boolean;
  protected readonly calm = calm();
  private density = 1;
  private width = 0;
  private height = 0;
  private cast: Cast | null = null;
  private castFor = 0;
  private running = 0;
  private last = 0;
  private visible = true;

  constructor(protected readonly canvas: HTMLCanvasElement) {
    this.inks = colours(canvas, INKS);
    this.dark = isDark(canvas);
  }

  /** Moves everything by so many seconds. True while there is more to come. */
  protected abstract step(seconds: number, time: number): boolean;
  protected abstract paint(context: CanvasRenderingContext2D): void;

  stop() {
    cancelAnimationFrame(this.running);
    this.running = 0;
    this.visible = false;
  }

  show(visible: boolean) {
    this.visible = visible;
    this.wake();
  }

  /** At once, because the new colours are photographed for the change of the lights. */
  repaint() {
    this.inks = colours(this.canvas, INKS);
    this.dark = isDark(this.canvas);
    this.cast = null;
    this.draw();
  }

  protected fit(width: number, height: number) {
    this.density = Math.min(2, window.devicePixelRatio || 1);
    [this.width, this.height] = [width, height];
    this.canvas.width = Math.round(width * this.density);
    this.canvas.height = Math.round(height * this.density);
  }

  protected wake() {
    if (this.running || !this.visible || this.width === 0) return;
    this.last = performance.now();
    this.running = requestAnimationFrame(this.frame);
  }

  private readonly frame = (time: number) => {
    this.running = 0;
    const seconds = Math.min(0.034, Math.max(0, time - this.last) / 1000);
    this.last = time;
    const more = this.step(seconds, time);
    this.draw();
    if (more && this.visible) this.running = requestAnimationFrame(this.frame);
  };

  protected draw() {
    const context = this.canvas.getContext("2d");
    if (!context || this.width === 0) return;
    this.flat(context);
    context.clearRect(0, 0, this.width, this.height);
    this.paint(context);
  }

  /** Back to px of the page after place(). */
  protected flat(context: CanvasRenderingContext2D) {
    context.setTransform(this.density, 0, 0, this.density, 0, 0);
  }

  /** Puts the origin on the floor, turned and in the size of whoever is drawn next. */
  protected place(context: CanvasRenderingContext2D, at: Spot, angle: number, size: number) {
    const k = size * this.density;
    const [cos, sin] = [Math.cos(angle) * k, Math.sin(angle) * k];
    context.setTransform(cos, sin, -sin, cos, at.x * this.density, at.y * this.density);
  }

  protected drawPool(context: CanvasRenderingContext2D, lamp: Lamp) {
    context.fillStyle = this.inks.pool;
    context.beginPath();
    context.arc(lamp.x, lamp.y, lamp.radius, 0, 2 * Math.PI);
    context.fill();
    if (this.dark) return;
    context.strokeStyle = this.inks.rim;
    context.lineWidth = 3;
    context.stroke();
  }

  protected drawChair(context: CanvasRenderingContext2D, at: Spot, angle: number, size: number) {
    this.place(context, at, angle, size);
    for (const { ink, path } of CHAIR_SHAPES) {
      context.fillStyle = ink === "back" ? this.inks["seat-back"] : this.inks.seat;
      context.fill(path);
    }
    this.flat(context);
  }

  protected drawPeople(context: CanvasRenderingContext2D, walkers: Walker[], size: number) {
    const cast = this.castOf(size);
    for (const who of walkers) {
      this.place(context, who, who.face, size * who.scale);
      if (who.seated) cast.drawSitting(context, who.figure);
      else cast.drawBody(context, who.figure, swingOf(who));
    }
    for (const who of walkers) {
      this.place(context, who, who.head, size * who.scale);
      cast.drawHead(context, who.figure);
    }
    this.flat(context);
  }

  /** All in one colour, so 2 shadows on top of each other are not darker than one. */
  protected drawShadows(
    context: CanvasRenderingContext2D,
    walkers: Walker[],
    size: number,
    lamp: Lamp | undefined,
    chair: { size: number; angle: number },
  ) {
    const cast = this.castOf(size);
    context.save();
    if (this.dark && lamp) {
      context.beginPath();
      context.arc(lamp.x, lamp.y, lamp.radius, 0, 2 * Math.PI);
      context.clip();
    }
    if (lamp) this.shadeChair(context, lamp, chair);
    for (const who of walkers) {
      let [angle, long] = [SUN, SHADOW.long];
      if (this.dark && lamp) {
        const far = Math.sqrt((who.x - lamp.x) ** 2 + (who.y - lamp.y) ** 2) / lamp.radius;
        if (far > 1 + size / lamp.radius) continue;
        long = Math.min(LAMP_SHADOW.near + far * LAMP_SHADOW.far, LAMP_SHADOW.longest);
        if (!who.seated) angle = Math.atan2(who.y - lamp.y, who.x - lamp.x);
      }
      const k = size * who.scale * this.density;
      const [cos, sin] = [Math.cos(angle) * k, Math.sin(angle) * k];
      const [length, wide] = [who.seated ? long / 2 : long, SHADOW.wide];
      const [x, y] = [who.x * this.density, who.y * this.density];
      context.setTransform(cos * length, sin * length, -sin * wide, cos * wide, x, y);
      // From the front, one leg hides behind the other.
      const seen = 0.25 + 0.75 * Math.abs(Math.sin(who.face - angle));
      cast.drawShadow(context, swingOf(who) * seen);
    }
    context.restore();
  }

  /** The shape of the chair, pulled along the light. */
  private shadeChair(
    context: CanvasRenderingContext2D,
    { x, y }: Spot,
    { size, angle }: { size: number; angle: number },
  ) {
    context.fillStyle = this.inks.shade;
    const reach = size * (this.dark ? 0.2 : 0.85);
    for (let i = 1; i <= 10; i++) {
      const off = (reach * i) / 10;
      const at = { x: x + Math.cos(SUN) * off, y: y + Math.sin(SUN) * off };
      this.place(context, at, angle, size);
      for (const { path } of CHAIR_SHAPES) context.fill(path);
    }
  }

  private castOf(size: number): Cast {
    if (!this.cast || size > this.castFor) {
      this.castFor = Math.max(9, size * 1.3);
      const wardrobe = this.dark ? DARK : LIGHT;
      this.cast = new Cast(this.castFor * this.density, wardrobe, this.inks.shade);
    }
    return this.cast;
  }
}

const swingOf = (who: Walker) => (who.stride < 0.08 ? 0 : Math.sin(who.gait) * who.stride);
