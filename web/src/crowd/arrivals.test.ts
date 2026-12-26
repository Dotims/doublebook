import { describe, expect, it } from "vitest";
import { Arrivals, type Plan } from "./arrivals";
import { columns } from "./columns";
import { random } from "./formation";

/** 100 people, one every 10 ms. The first one gets the seat. */
const room = (width: number): Plan => ({
  width,
  height: 300,
  size: 2.5,
  rows: [
    { x: 0, y: 0, width, height: 100 },
    { x: 0, y: 100, width, height: 200 },
  ],
  guests: Array.from({ length: 100 }, (_, i) => ({
    x: ((i + 0.5) / 100) * width,
    y: i === 0 ? 50 : 280,
    at: 10 * i,
    row: i === 0 ? 0 : 1,
    won: i === 0,
  })),
});

const count = (people: Arrivals) => people.inside.filter(Boolean).length;

const inPlace = (people: Arrivals) =>
  people.walkers.filter(({ x, y }, i) => {
    const place = people.plan.guests[i];
    return Math.hypot(x - place.x, y - place.y) < 1;
  }).length;

function run(people: Arrivals, seconds: number, now: number) {
  for (let t = 0; t < seconds; t += 1 / 60) people.step(1 / 60, now);
}

describe("people who come in", () => {
  it("come at the moment of their answer and walk to their places", () => {
    const people = new Arrivals(room(1000), 40);
    expect(count(people)).toBe(0);

    people.step(1 / 60, 495);
    expect(count(people)).toBe(50);
    expect(inPlace(people)).toBe(0);

    run(people, 2, 495);
    expect(count(people)).toBe(50);
    expect(inPlace(people)).toBe(50);
    expect(people.walkers.map((who) => who.seated).indexOf(true)).toBe(0);
  });

  it("wait at the door when the room changes its size in the middle of a race", () => {
    const people = new Arrivals(room(1000), 40);
    run(people, 0.5, 495);

    const smaller = new Arrivals(room(600), 40, people);

    expect(count(smaller)).toBe(50);
    expect(inPlace(smaller)).toBe(50);
    run(smaller, 0.5, 495);
    expect(count(smaller)).toBe(50);
  });

  it("walk in one by one without a race too, whatever happens to the room", () => {
    const people = new Arrivals(room(1000), 40);
    run(people, 0.5, Number.POSITIVE_INFINITY);
    const before = count(people);
    expect(before).toBeGreaterThan(20);
    expect(before).toBeLessThan(50);

    const smaller = new Arrivals(room(600), 40, people);
    expect(count(smaller)).toBe(before);

    run(smaller, 3, Number.POSITIVE_INFINITY);
    expect(inPlace(smaller)).toBe(100);
  });

  it("all reach their places in long columns, and then nothing moves any more", () => {
    const [size, width, rand] = [8, 400, random(7)];
    const moments = Array.from({ length: 150 }, () => 1000 * rand());
    const row = { x: 0, y: 0, width, height: 400 };
    const spots = columns(
      moments.map((at) => at / 1000),
      width,
      size,
    );
    const guests = spots.map(({ x, y }, i) => ({
      x,
      y: row.height + y,
      at: moments[i],
      row: 0,
      won: false,
    }));
    const people = new Arrivals({ width, height: 400, rows: [row], guests, size }, 40);

    for (let t = 0; t < 1000; t += 1000 / 180) people.step(1 / 60, t);
    run(people, 3, Number.POSITIVE_INFINITY);

    expect(inPlace(people)).toBe(150);
    expect(people.step(1 / 60, Number.POSITIVE_INFINITY)).toBe(false);
  });

  it.each([60, 20])("never step over the line at %d pictures a second", (rate) => {
    const people = new Arrivals({ ...room(1000), size: 8 }, 40);
    let over = 0;
    for (let t = 0; t < 3; t += 1 / rate) {
      people.step(1 / rate, Number.POSITIVE_INFINITY);
      over = Math.max(over, ...people.walkers.map(({ y, goal }) => y - goal.y));
    }
    expect(inPlace(people)).toBe(100);
    expect(over).toBeLessThan(1);
  });

  it("stand in place at once if nothing may move", () => {
    const people = new Arrivals(room(1000), 40);
    people.settle(Number.POSITIVE_INFINITY);
    expect(inPlace(people)).toBe(100);
    expect(people.walkers[0].seated).toBe(true);
  });
});
