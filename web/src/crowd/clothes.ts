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
