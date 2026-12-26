import { type Camera, project, type View } from "./camera";
import { FRONT_ROW, type Hall, type Polar, ROW_PITCH, type Wedge } from "./hall";
import { FAR, type Stalls } from "./Stalls";
import type { Seats } from "./seats";

export const density = () => Math.min(3, window.devicePixelRatio || 1);

/** Where the camera is, and what it sees. */
export interface Look {
  camera: Camera;
  view: View;
}

/** A section that was drawn before, so the camera can move it as a whole. */
interface Slide extends Look {
  canvas: HTMLCanvasElement;
}

/** So many seats can be drawn one by one in every frame, by a slow computer too. */
const QUICK = 1000;

/** Moves the origin to a place in the hall, with the stage below. False if it is out of sight. */
export function stand(
  context: CanvasRenderingContext2D,
  place: Polar,
  { camera, view }: Look,
): boolean {
  const at = project(place, camera, view);
  const margin = camera.scale * 2;
  const inSight =
    at.x > -margin && at.y > -margin && at.x < view.width + margin && at.y < view.height + margin;
  if (inSight) turnTo(context, at);
  return inSight;
}

function turnTo(context: CanvasRenderingContext2D, at: { x: number; y: number; turn: number }) {
  const [cos, sin, d] = [Math.cos(at.turn), Math.sin(at.turn), density()];
  context.setTransform(cos * d, sin * d, -sin * d, cos * d, at.x * d, at.y * d);
}

const middleOf = (wedge: Wedge) => (wedge.left + wedge.right) / 2;

/**
 * Draws all seats of the hall: one by one while the camera rests, and while it moves as pictures
 * of whole sections, because 5,000 seats are too many for a sixtieth of a second.
 */
export class Rows {
  /** Where every seat is, by its number. */
  readonly spots: Polar[];
  private readonly far = new Map<Wedge, Slide>();
  private readonly near = new Map<Wedge, Slide>();

  constructor(
    private readonly hall: Hall,
    private readonly seats: Seats,
    private stalls: Stalls,
  ) {
    this.spots = Array.from({ length: hall.seats + 1 }, (_, seat) => hall.polar(Math.max(1, seat)));
  }

  /** The seats have other colours now. */
  dress(stalls: Stalls) {
    this.stalls = stalls;
    this.forget();
  }

  /** The pictures have the wrong size now. */
  forget() {
    this.far.clear();
    this.near.clear();
  }

  /** @param moving whether the next frame looks different anyway */
  draw(
    context: CanvasRenderingContext2D,
    look: Look,
    moving: boolean,
    strengthOf: (wedge: Wedge) => number,
  ) {
    const whole = moving && this.inSight(look) > QUICK;
    for (const wedge of this.hall.wedges) {
      context.globalAlpha = strengthOf(wedge);
      const near = look.camera.scale < FAR ? undefined : this.near.get(wedge);
      const slide = whole && (near ?? this.far.get(wedge));
      if (slide) this.show(context, look, slide);
      else this.drawSection(context, look, wedge);
    }
  }

  /** Draws one seat again, also in the pictures. */
  change(context: CanvasRenderingContext2D, look: Look, seat: number) {
    this.drawSeat(context, look, seat, true);
    const wedge = this.hall.place(seat).section as Wedge;
    for (const slide of [this.far.get(wedge), this.near.get(wedge)]) {
      const picture = slide?.canvas.getContext("2d");
      if (slide && picture) this.drawSeat(picture, slide, seat, true);
    }
  }

  /** Takes the next picture that the camera will need, one in a frame. False if it has them all. */
  prepare(goal: Look): boolean {
    const { camera } = goal;
    const slides = camera.scale < FAR ? this.far : this.near;
    if (this.inSight(goal) <= QUICK) return false;
    const fits = (wedge: Wedge) => {
      const ratio = (slides.get(wedge)?.camera.scale ?? 0) / camera.scale;
      return ratio > 0.7 && ratio < 1.5;
    };
    const away = (wedge: Wedge) => Math.abs(middleOf(wedge) - camera.angle);
    const reach = (goal.view.width / 2 / camera.scale + 1) / FRONT_ROW;
    const [next] = this.hall.wedges
      .filter((wedge) => !fits(wedge) && away(wedge) - (wedge.left - wedge.right) / 2 < reach)
      .sort((a, b) => away(a) - away(b));
    if (next) slides.set(next, this.take(next, camera.scale));
    return next !== undefined;
  }

  /** About how many seats are on the screen. */
  private inSight({ camera, view }: Look): number {
    const area = (view.width - view.right) * (view.height - view.bottom);
    return Math.min(this.hall.seats, area / (camera.scale ** 2 * ROW_PITCH));
  }

  private take(wedge: Wedge, scale: number): Slide {
    const half = (wedge.left - wedge.right) / 2;
    const front = (FRONT_ROW - 1) * Math.cos(half);
    const back = FRONT_ROW + wedge.rows * ROW_PITCH + 1;
    const view: View = {
      width: 2 * (back * Math.sin(half) + 1) * scale,
      height: (back - front) * scale,
      top: 0,
      right: 0,
      bottom: 0,
    };
    const canvas = document.createElement("canvas");
    canvas.width = Math.ceil(view.width * density());
    canvas.height = Math.ceil(view.height * density());
    const slide = {
      canvas,
      view,
      camera: { angle: middleOf(wedge), radius: (front + back) / 2, scale },
    };
    const context = canvas.getContext("2d");
    if (context) this.drawSection(context, slide, wedge);
    return slide;
  }

  private show(context: CanvasRenderingContext2D, look: Look, { canvas, camera, view }: Slide) {
    turnTo(context, project(camera, look.camera, look.view));
    const grown = look.camera.scale / camera.scale;
    const [width, height] = [view.width * grown, view.height * grown];
    context.drawImage(canvas, -width / 2, -height / 2, width, height);
  }

  private drawSection(context: CanvasRenderingContext2D, look: Look, wedge: Wedge) {
    const end = wedge.firstSeat + wedge.rows * wedge.cols;
    for (let seat = wedge.firstSeat; seat < end; seat++) this.drawSeat(context, look, seat, false);
  }

  private drawSeat(context: CanvasRenderingContext2D, look: Look, seat: number, clear: boolean) {
    if (!stand(context, this.spots[seat], look)) return;
    const { scale } = look.camera;
    if (clear) context.clearRect(-0.43 * scale, -0.6 * scale, 0.86 * scale, 1.08 * scale);
    this.stalls.draw(context, this.seats.state(seat) ?? "F", seat, scale, density());
  }
}
