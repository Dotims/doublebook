import { describe, expect, it } from "vitest";
import {
  approach,
  type Camera,
  closeUp,
  overview,
  pan,
  project,
  stageOf,
  still,
  uncover,
  unproject,
  type View,
} from "./camera";
import { Hall, ROW_PITCH } from "./hall";

const hall = new Hall(
  ["A", "B", "C", "D", "E"].map((name, i) => ({
    name,
    firstSeat: 1 + i * 1000,
    rows: 25,
    cols: 40,
    priceCents: 17000 - i * 2000,
  })),
);
const desktop: View = { width: 1200, height: 600, top: 0, right: 0, bottom: 0 };
const panel: View = { ...desktop, right: 400 };
const phone: View = { width: 390, height: 844, top: 64, right: 0, bottom: 190 };

const MOUSE = 9;
const FINGER = 28;

/** The corners of what can be hit for one seat. */
function cell(seat: number, camera: Camera, view: View) {
  const { angle, radius } = hall.polar(seat);
  const half = (hall.wedges[0].left - hall.wedges[0].right) / 80;
  return [-1, 1].flatMap((side) =>
    [-0.5, 0.5].map((row) =>
      project({ angle: angle + side * half, radius: radius + row * ROW_PITCH }, camera, view),
    ),
  );
}

describe("the camera", () => {
  it("finds the seat under the pointer from every position", () => {
    const looks: [Camera, View][] = [
      [overview(hall, desktop), desktop],
      [closeUp(hall.wedges[0], hall.polar(3001), panel, 14), panel],
      [closeUp(hall.wedges[4], hall.polar(4321), phone, 24), phone],
    ];
    for (const [camera, view] of looks) {
      for (const seat of [1, 1040, 2500, 3001, 4999]) {
        const point = project(hall.polar(seat), camera, view);
        expect(hall.seatAt(unproject(point, camera, view))).toBe(seat);
      }
    }
  });

  it("shows the whole ring first, standing on the bottom edge", () => {
    const camera = overview(hall, desktop);
    const left = project(hall.polar(3001 + 24 * 40), camera, desktop);
    const top = project({ angle: Math.PI / 2, radius: hall.radius }, camera, desktop);
    const stage = project({ angle: Math.PI / 2, radius: 0 }, camera, desktop);

    expect(left.x).toBeGreaterThan(0);
    expect(top.y).toBeGreaterThanOrEqual(0);
    expect(stage.y).toBeCloseTo(desktop.height);
  });

  it("keeps a hall even in a window of a few pixels", () => {
    const camera = overview(hall, { ...phone, width: 16 });

    expect(camera.scale).toBeGreaterThan(0);
    expect(stageOf(camera.scale)).toBe(0);
  });

  it("turns the chosen section so that its rows are level", () => {
    const wedge = hall.wedges[0];
    const camera = closeUp(wedge, hall.polar(3001), desktop, 14);
    const middleOfRow = project(hall.polar(wedge.firstSeat + 20), camera, desktop);

    expect(Math.abs(middleOfRow.turn)).toBeLessThan(0.02);
  });

  it("has no seat of an open section under the panel, on any screen with a mouse", () => {
    const screens = [
      { width: 929, height: 592 },
      { width: 1185, height: 628 },
      { width: 1200, height: 636 },
      { width: 1200, height: 420 },
    ];
    for (const screen of screens) {
      const view: View = { ...screen, top: 0, right: 400, bottom: 0 };
      for (const wedge of hall.wedges) {
        const camera = closeUp(wedge, hall.polar(wedge.firstSeat), view, MOUSE);
        const seats = Array.from(
          { length: wedge.rows * wedge.cols },
          (_, i) => wedge.firstSeat + i,
        );
        const corners = seats.flatMap((seat) => cell(seat, camera, view));
        const hidden = corners.filter(
          ({ x, y }) => x < 0 || x > view.width - view.right || y < 0 || y > view.height,
        );
        expect(hidden).toEqual([]);
      }
    }
  });

  it("fills a phone with seats from the button above to the panel below", () => {
    for (const wedge of hall.wedges) {
      const front = closeUp(wedge, hall.polar(wedge.firstSeat + 20), phone, FINGER);
      const { angle } = hall.polar(wedge.firstSeat + 20);
      const edge = stageOf(front.scale) / front.scale;
      const stage = project({ angle, radius: edge }, front, phone);
      expect(stage.y).toBeGreaterThan(phone.height - phone.bottom - 30);
      expect(stage.y).toBeLessThan(phone.height - phone.bottom);

      const back = closeUp(wedge, hall.polar(wedge.firstSeat + 24 * 40 + 20), phone, FINGER);
      const lastRow = project(hall.polar(wedge.firstSeat + 24 * 40 + 20), back, phone);
      expect(lastRow.y).toBeGreaterThan(phone.top + 10);
      expect(lastRow.y).toBeLessThan(phone.top + 40);
    }
  });

  it("gives a finger at least 24 px for every seat", () => {
    const wedge = hall.wedges[1];
    const camera = closeUp(wedge, hall.polar(wedge.firstSeat), phone, FINGER);
    const [a, b, c] = cell(wedge.firstSeat + 5, camera, phone);

    expect(Math.hypot(a.x - c.x, a.y - c.y)).toBeGreaterThanOrEqual(24);
    expect(Math.hypot(a.x - b.x, a.y - b.y)).toBeGreaterThanOrEqual(24);
  });

  it("does not move the picture when the panel grows", () => {
    const camera = closeUp(hall.wedges[2], hall.polar(420), phone, FINGER);
    const taller = { ...phone, bottom: 300 };
    const before = project(hall.polar(420), camera, phone);
    const after = project(hall.polar(420), still(camera, phone, taller), taller);

    expect(after.x).toBeCloseTo(before.x);
    expect(after.y).toBeCloseTo(before.y);
  });

  it("never pans past the seats", () => {
    let camera = closeUp(hall.wedges[0], hall.polar(3001), phone, FINGER);
    for (let i = 0; i < 50; i++) camera = pan(camera, 200, -200, phone, hall);
    const corner = project(hall.polar(3001), camera, phone);

    expect(corner.x).toBeGreaterThan(0);
    expect(corner.x).toBeLessThan(80);
    expect(corner.y).toBeLessThan(phone.height - phone.bottom);
    expect(corner.y).toBeGreaterThan(phone.height - phone.bottom - 120);
  });

  it("arrives at its target instead of creeping towards it for ever", () => {
    const target = closeUp(hall.wedges[1], hall.polar(1001), desktop, 14);
    let [camera, view, frames] = [overview(hall, desktop), desktop, 0];
    while ((camera !== target || view !== panel) && frames < 200) {
      camera = approach(camera, target, 1 / 60);
      view = uncover(view, panel, 1 / 60);
      frames++;
    }
    expect(frames).toBeLessThan(90);
  });
});
