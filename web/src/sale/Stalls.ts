import { fill } from "../crowd/Cast";
import { AUDIENCE, DIM_AUDIENCE, everybody, type Person } from "../crowd/clothes";
import { CHAIR, HEADS, type Ink, type Shape, SITTING } from "../crowd/figure";
import type { SeatState } from "./seats";

export type Picture = SeatState | "chosen" | "you";

type Colour = "free" | "free-back" | "held" | "sold" | "sold-seat" | "behind" | "ink";

/** Parts of the distance between two seats: half of a chair's width, and of a person's. */
const CHAIR_SIZE = 0.4 / 1.1;
const PERSON = 0.31;
/** How far a picture reaches from its middle. */
const REACH = 0.64;
const AUDIENCE_SIZE = 24;
/** In a smaller seat nobody could make out a person, so everything is a mark. In px of the page. */
export const FAR = 11;
/** The columns of a sheet. The audience follows. */
const [FREE, HELD, CHOSEN, YOU_SIT, FREE_MARK, HELD_MARK, SOLD_MARK, AUDIENCE_FROM] = [
  0, 1, 2, 3, 4, 5, 6, 7,
];

const YOU: Person = {
  inks: { shirt: "#ffffff", hair: "#4b2018", skin: "#f0c3a2", legs: "#2a1121" },
  head: 2,
};

/** A shadow behind everything that stands, away from the light on the stage. */
const BEHIND: Shape[] = [
  { ink: "back", path: "M-.7-1H-1.15A.35.35 0 0 0-1.5-.65V.65A.35.35 0 0 0-1.15 1H-.7Z" },
];

/** Everybody has the same place in the hall every time. */
const whoSits = (seat: number) => (Math.imul(seat, 0x9e3779b1) >>> 16) % AUDIENCE_SIZE;

function columnOf(picture: Picture, seat: number, size: number): number {
  const far = size < FAR;
  switch (picture) {
    case "F":
      return far ? FREE_MARK : FREE;
    case "H":
      return far ? HELD_MARK : HELD;
    case "S":
      return far ? SOLD_MARK : AUDIENCE_FROM + whoSits(seat);
    case "chosen":
      return CHOSEN;
    case "you":
      return YOU_SIT;
  }
}

/** The seats of the hall from above, drawn once for every size and then only copied. */
export class Stalls {
  private readonly sheets = new Map<number, HTMLCanvasElement>();
  private readonly audience: Person[];

  constructor(
    private readonly palette: Record<Colour, string>,
    dark: boolean,
  ) {
    this.audience = everybody(dark ? DIM_AUDIENCE : AUDIENCE, AUDIENCE_SIZE);
  }

  /**
   * Copies a seat to the origin, with the stage below it.
   *
   * @param size px of the page between two seats
   * @param density px of the screen for one of the page
   */
  draw(
    context: CanvasRenderingContext2D,
    picture: Picture,
    seat: number,
    size: number,
    density: number,
  ) {
    const level = 2 ** (Math.ceil(Math.log2(size * density) * 2) / 2);
    const sheet = this.sheets.get(level) ?? this.print(level);
    const cell = sheet.height;
    const column = columnOf(picture, seat, size);
    const half = REACH * size;
    context.drawImage(sheet, column * cell, 0, cell, cell, -half, -half, 2 * half, 2 * half);
  }

  private print(level: number): HTMLCanvasElement {
    const sheet = document.createElement("canvas");
    const cell = Math.ceil(level * REACH * 2);
    sheet.height = cell;
    sheet.width = cell * (AUDIENCE_FROM + AUDIENCE_SIZE);
    this.sheets.set(level, sheet);
    const context = sheet.getContext("2d");
    if (!context) return sheet;
    const { palette } = this;
    const place = (column: number, size: number, back = 0) => {
      const k = size * level;
      // The figures look to the right, and the stage is below.
      context.setTransform(0, k, -k, 0, (column + 0.5) * cell, cell / 2 - back * level);
    };
    const chair = (column: number, inks: Partial<Record<Ink, string>>) => {
      place(column, CHAIR_SIZE);
      // The light on the seats of the visitor leaves no shadow.
      if (column !== CHOSEN && column !== YOU_SIT) {
        fill(context, BEHIND, { back: palette.behind });
      }
      fill(context, CHAIR, inks);
    };
    const sit = (column: number, { inks, head }: Person) => {
      place(column, PERSON, 0.08);
      fill(context, SITTING, inks);
      fill(context, HEADS[head], inks);
    };
    const free = { seat: palette.free, back: palette["free-back"] };
    chair(FREE, free);
    chair(HELD, { seat: palette.held, back: palette.held });
    context.strokeStyle = palette.ink;
    context.lineWidth = 0.24;
    context.lineJoin = "round";
    for (const { path } of CHAIR) context.stroke(new Path2D(path));
    chair(CHOSEN, free);
    chair(YOU_SIT, free);
    sit(YOU_SIT, YOU);
    this.audience.forEach((person, i) => {
      chair(AUDIENCE_FROM + i, { seat: palette["sold-seat"], back: palette["sold-seat"] });
      sit(AUDIENCE_FROM + i, person);
    });

    const square = (column: number, half: number, colour: string) => {
      place(column, 1);
      context.fillStyle = colour;
      context.beginPath();
      context.roundRect(-half, -half, 2 * half, 2 * half, 0.12);
      context.fill();
    };
    square(FREE_MARK, 0.4, palette.free);
    square(HELD_MARK, 0.44, palette.ink);
    square(HELD_MARK, 0.28, palette.held);
    place(SOLD_MARK, 1);
    context.fillStyle = palette.sold;
    context.beginPath();
    context.arc(0, 0, 0.29, 0, 2 * Math.PI);
    context.fill();
    return sheet;
  }
}
