import { HEADS, type Ink } from "./figure.ts";
import { random } from "./formation.ts";

/** What people wear. */
export interface Wardrobe {
  shirts: string[];
  hair: string[];
  skin: string[];
  hats: [hat: string, band: string][];
  legs: string;
  phone: string;
}

/** Nobody wears the blue of the chair. */
export const LIGHT: Wardrobe = {
  shirts: ["#2a1121", "#fff3ea", "#8c2f46", "#1f6f78", "#2a1121", "#f2c14e", "#8c2f46", "#fff3ea"],
  hair: ["#1a0a14", "#4b2018", "#7a4a2c", "#e8c39a", "#1a0a14"],
  skin: ["#f0c3a2", "#b9775a", "#7d4a38", "#e2a884"],
  hats: [
    ["#fff3ea", "#8c2f46"],
    ["#1f6f78", "#14505a"],
    ["#2a1121", "#4a2338"],
  ],
  legs: "#1a0a14",
  phone: "#ffffff",
};

/** Dark clothes would disappear on a dark floor. */
export const DARK: Wardrobe = {
  ...LIGHT,
  shirts: ["#cf5566", "#fff0e6", "#2f8f99", "#fff0e6", "#f2c14e", "#fbc9b4", "#cf5566", "#2f8f99"],
  hair: ["#4b2018", "#7a4a2c", "#e8c39a", "#3a1a26", "#a86a42"],
  hats: [
    ["#fff0e6", "#cf5566"],
    ["#2f8f99", "#1c6770"],
    ["#f2c14e", "#b98a1f"],
  ],
  legs: "#4a2338",
};

/** Those who sit in the hall. White is left to the visitor. */
export const AUDIENCE: Wardrobe = {
  ...LIGHT,
  shirts: ["#2a1121", "#7b2239", "#14505a", "#4b2018", "#2a1121", "#63283a", "#3a2140", "#7b2239"],
  hats: [
    ["#4b2018", "#2a1121"],
    ["#14505a", "#0c3a42"],
  ],
};

/** The same people while the light is on the stage. */
export const DIM_AUDIENCE: Wardrobe = {
  shirts: ["#8a6473", "#a3596a", "#4f7f88", "#94707e", "#8a6473", "#9a7360", "#7a6a92", "#a3596a"],
  hair: ["#4a2a3c", "#5f3f45", "#75524c", "#a68a7c", "#4a2a3c"],
  skin: ["#b8948a", "#96705f", "#6e4c48", "#a88274"],
  hats: [
    ["#94707e", "#5f3f45"],
    ["#4f7f88", "#335a62"],
  ],
  legs: "#4a2a3c",
  phone: "#c99a90",
};

export interface Person {
  inks: Partial<Record<Ink, string>>;
  /** Hair or a hat, one of HEADS. */
  head: number;
}

/** The same people every time. */
export function everybody(wardrobe: Wardrobe, count: number): Person[] {
  const rand = random(41);
  const pick = <T>(from: T[]) => from[Math.floor(rand() * from.length)];
  return Array.from({ length: count }, (_, i) => {
    const [hat, band] = pick(wardrobe.hats);
    const inks = {
      shirt: wardrobe.shirts[i % wardrobe.shirts.length],
      hair: pick(wardrobe.hair),
      skin: pick(wardrobe.skin),
      legs: wardrobe.legs,
      phone: wardrobe.phone,
      hat,
      band,
    };
    // Hats are rarer than hair.
    const bare = HEADS.length - 2;
    const covered = rand() < 0.16;
    const head = covered ? bare + Math.floor(rand() * 2) : Math.floor(rand() * bare);
    return { inks, head };
  });
}
