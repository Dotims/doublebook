import { FRONT_ROW, type Hall, type Polar, ROW_PITCH, type Wedge } from "./hall";

/** Looks at a point of the hall with the stage always at the bottom. Scale is px per unit. */
export interface Camera extends Polar {
  scale: number;
}

/** The size of the map, and how much of it is covered at 3 of its sides. */
export interface View {
  width: number;
  height: number;
  top: number;
  right: number;
  bottom: number;
}

export interface Point {
  x: number;
  y: number;
}

const LARGEST = 48;
const SMALLEST = 8;

/** Px left free around the seats: for the name of the section, the row numbers, and some air. */
const FRONT = 62;
const SIDE = 30;
const BACK = 10;

const middle = (view: View): Point => ({
  x: (view.width - view.right) / 2,
  y: (view.height - view.bottom + view.top) / 2,
});

/** Where a point of the hall is on the screen, and how far it is turned clockwise. */
export function project(at: Polar, camera: Camera, view: View): Point & { turn: number } {
  const angle = at.angle - camera.angle + Math.PI / 2;
  const { x, y } = middle(view);
  return {
    x: x + camera.scale * at.radius * Math.cos(angle),
    y: y - camera.scale * (at.radius * Math.sin(angle) - camera.radius),
    turn: Math.PI / 2 - angle,
  };
}

export function unproject(point: Point, camera: Camera, view: View): Polar {
  const x = (point.x - middle(view).x) / camera.scale;
  const y = (middle(view).y - point.y) / camera.scale + camera.radius;
  const angle = Math.atan2(y, x) - Math.PI / 2 + camera.angle;
  // atan2 jumps by a full turn below the stage, where no seat is.
  return { angle: angle < -Math.PI / 2 ? angle + 2 * Math.PI : angle, radius: Math.hypot(x, y) };
}

/** The whole ring, standing on the bottom edge. */
export function overview(hall: Hall, view: View): Camera {
  const scale = Math.min(view.width / (2 * hall.radius + 1), view.height / (hall.radius + 1));
  return { angle: Math.PI / 2, radius: (view.height - middle(view).y) / scale, scale };
}

/** One section fills the view. On a small screen only a part of it, around the given point. */
export function closeUp(wedge: Wedge, around: Polar, view: View, smallest: number): Camera {
  const depth = wedge.rows * ROW_PITCH;
  const width = 2 * (FRONT_ROW + depth) * Math.sin((wedge.left - wedge.right) / 2);
  const byWidth = (view.width - view.right - 2 * SIDE) / width;
  const byHeight = (view.height - view.top - view.bottom - FRONT - BACK) / depth;
  const whole = Math.min(byWidth, byHeight, 30);
  const scale = whole >= smallest ? whole : Math.max(smallest, byHeight);
  return keepInside({ ...around, scale }, view, wedge.left, wedge.right, FRONT_ROW + depth);
}

/** Panning moves along the ring, so the rows stay level. */
export function pan(camera: Camera, dx: number, dy: number, view: View, hall: Hall): Camera {
  const moved = {
    ...camera,
    angle: camera.angle + dx / (camera.scale * camera.radius),
    radius: camera.radius + dy / camera.scale,
  };
  return within(moved, view, hall);
}

export function zoom(camera: Camera, ratio: number, view: View, hall: Hall): Camera {
  const scale = Math.min(LARGEST, Math.max(SMALLEST, camera.scale * ratio));
  return within({ ...camera, scale }, view, hall);
}

/** The closest camera that does not look past the hall. */
export function within(camera: Camera, view: View, hall: Hall): Camera {
  const first = hall.wedges[0];
  const last = hall.wedges[hall.wedges.length - 1];
  return keepInside(camera, view, first.left, last.right, hall.radius);
}

/** The camera that shows the same picture after the covered part of the view has changed. */
export function still(camera: Camera, before: View, after: View): Camera {
  const [from, to] = [middle(before), middle(after)];
  return {
    ...camera,
    angle: camera.angle + (from.x - to.x) / (camera.scale * camera.radius),
    radius: camera.radius + (from.y - to.y) / camera.scale,
  };
}

function keepInside(camera: Camera, view: View, left: number, right: number, back: number): Camera {
  const { scale } = camera;
  const high = (view.height - view.top - view.bottom) / 2;
  const wide = (view.width - view.right) / 2 - SIDE;
  const radius = between(
    camera.radius,
    FRONT_ROW + (high - FRONT) / scale,
    back - (high - BACK) / scale,
  );
  const turn = wide / (scale * radius);
  return { scale, radius, angle: between(camera.angle, right + turn, left - turn) };
}

/** The middle if there is more room than needed. */
const between = (value: number, low: number, high: number) =>
  low > high ? (low + high) / 2 : Math.min(high, Math.max(low, value));

/** One frame closer to the target. Returns the target itself when nobody could see a difference. */
export function approach(camera: Camera, target: Camera, seconds: number): Camera {
  const part = 1 - Math.exp(-seconds * 9);
  const next = {
    angle: camera.angle + (target.angle - camera.angle) * part,
    radius: camera.radius + (target.radius - camera.radius) * part,
    scale: camera.scale * (target.scale / camera.scale) ** part,
  };
  const close =
    Math.abs(next.angle - target.angle) * target.radius * target.scale < 0.3 &&
    Math.abs(next.radius - target.radius) * target.scale < 0.3 &&
    Math.abs(next.scale / target.scale - 1) < 0.0005;
  return close ? target : next;
}
