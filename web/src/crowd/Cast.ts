import type { Wardrobe } from "./clothes.ts";
import { body, HEADS, type Ink, type Shape, SITTING, shadow } from "./figure.ts";
import { random } from "./formation.ts";

export const FIGURES = 40;
/** Swings of the legs from -1 to 1. The one in the middle stands. */
const SWINGS = 9;
const STANDING = (SWINGS - 1) / 2;
const HEAD = SWINGS;
const SEATED = SWINGS + 1;
/** Room around a figure, in halves of the shoulders. */
const REACH = 1.5;
/** How far a shadow goes to one side, as a part of its length. */
const ACROSS = 0.44;

/** Who wears the second shirt of the wardrobe, which is white under all lights. */
export const inWhite = (figure: number) => figure % 8 === 1;

/** Everybody who can be on the floor, drawn once and then only copied. */
export class Cast {
  private readonly sheet = document.createElement("canvas");
  private readonly shadows = document.createElement("canvas");
  private readonly cell: number;
  private readonly long: number;

  /** @param size half of the shoulders of the largest person, in pixels of the screen */
  constructor(size: number, wardrobe: Wardrobe, shade: string) {
    this.cell = Math.ceil(size * REACH * 2);
    this.sheet.width = this.cell * (SWINGS + 2);
    this.sheet.height = this.cell * FIGURES;
    this.dress(size, wardrobe);
    this.long = Math.ceil(size * 6);
    this.shadows.width = this.long + 2;
    this.shadows.height = Math.ceil(this.long * ACROSS * 2) * SWINGS;
    this.castShadows(shade);
  }

  private dress(size: number, wardrobe: Wardrobe) {
    const context = this.sheet.getContext("2d");
    if (!context) return;
    const rand = random(41);
    const pick = <T>(from: T[]) => from[Math.floor(rand() * from.length)];
    const middle = (index: number) => (index + 0.5) * this.cell;
    for (let figure = 0; figure < FIGURES; figure++) {
      const [hat, band] = pick(wardrobe.hats);
      const inks: Partial<Record<Ink, string>> = {
        shirt: wardrobe.shirts[figure % wardrobe.shirts.length],
        hair: pick(wardrobe.hair),
        skin: pick(wardrobe.skin),
        legs: wardrobe.legs,
        phone: wardrobe.phone,
        hat,
        band,
      };
      const draw = (column: number, shapes: Shape[]) => {
        context.setTransform(size, 0, 0, size, middle(column), middle(figure));
        for (const { ink, path } of shapes) {
          context.fillStyle = inks[ink] ?? "transparent";
          context.fill(new Path2D(path));
        }
      };
      for (let i = 0; i < SWINGS; i++) draw(i, body(i / STANDING - 1));
      // Hats are rarer than hair.
      const bare = HEADS.length - 2;
      const covered = rand() < 0.16;
      draw(HEAD, HEADS[covered ? bare + Math.floor(rand() * 2) : Math.floor(rand() * bare)]);
      draw(SEATED, SITTING);
    }
  }

  private castShadows(shade: string) {
    const context = this.shadows.getContext("2d");
    if (!context) return;
    const tall = this.shadows.height / SWINGS;
    context.fillStyle = shade;
    for (let i = 0; i < SWINGS; i++) {
      context.setTransform(this.long, 0, 0, this.long, 1, (i + 0.5) * tall);
      context.fill(new Path2D(shadow(i / STANDING - 1)));
    }
  }

  drawBody(context: CanvasRenderingContext2D, figure: number, swing: number) {
    this.copy(context, Math.round((swing + 1) * STANDING), figure);
  }

  drawHead(context: CanvasRenderingContext2D, figure: number) {
    this.copy(context, HEAD, figure);
  }

  drawSitting(context: CanvasRenderingContext2D, figure: number) {
    this.copy(context, SEATED, figure);
  }

  private copy(context: CanvasRenderingContext2D, column: number, row: number) {
    const { cell } = this;
    const [x, y, whole] = [column * cell, row * cell, REACH * 2];
    context.drawImage(this.sheet, x, y, cell, cell, -REACH, -REACH, whole, whole);
  }

  /** From the feet at the origin to the right, 1 long. */
  drawShadow(context: CanvasRenderingContext2D, swing: number) {
    const [wide, tall] = [this.shadows.width, this.shadows.height / SWINGS];
    const row = Math.round((swing + 1) * STANDING);
    const [length, across] = [wide / this.long, tall / this.long];
    const from = -1 / this.long;
    context.drawImage(this.shadows, 0, row * tall, wide, tall, from, -across / 2, length, across);
  }
}
