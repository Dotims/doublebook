/**
 * People and the chair as seen from the lighting rig, as SVG path data. Everybody looks to the
 * right, and 1 is half of the shoulders.
 */
export type Ink = "legs" | "shirt" | "skin" | "hair" | "hat" | "band" | "phone" | "back" | "seat";

export interface Shape {
  ink: Ink;
  path: string;
}

const n = (value: number) => Math.round(value * 1000) / 1000;

const oval = (x: number, y: number, rx: number, ry = rx) =>
  `M${n(x - rx)} ${n(y)}a${n(rx)} ${n(ry)} 0 1 0 ${n(2 * rx)} 0a${n(rx)} ${n(ry)} 0 1 0 ${n(-2 * rx)} 0Z`;

/** A line with round ends. */
function limb(x1: number, y1: number, x2: number, y2: number, r: number): string {
  const long = Math.hypot(x2 - x1, y2 - y1) || 1;
  const [ax, ay] = [(-(y2 - y1) / long) * r, ((x2 - x1) / long) * r];
  const arc = `A${n(r)} ${n(r)} 0 0 0`;
  return `M${n(x1 + ax)} ${n(y1 + ay)}L${n(x2 + ax)} ${n(y2 + ay)}${arc} ${n(x2 - ax)} ${n(y2 - ay)}L${n(x1 - ax)} ${n(y1 - ay)}${arc} ${n(x1 + ax)} ${n(y1 + ay)}Z`;
}

const box = (x: number, y: number, w: number, h: number, r: number) =>
  `M${n(x + r)} ${n(y)}h${n(w - 2 * r)}a${r} ${r} 0 0 1 ${r} ${r}v${n(h - 2 * r)}a${r} ${r} 0 0 1 ${-r} ${r}h${n(2 * r - w)}a${r} ${r} 0 0 1 ${-r} ${-r}v${n(2 * r - h)}a${r} ${r} 0 0 1 ${r} ${-r}Z`;

const SHOULDERS = limb(-0.04, -0.6, -0.04, 0.6, 0.42);

/** Without the head. A swing of 0 stands and reads the phone, 1 and -1 are the longest steps. */
export function body(swing: number): Shape[] {
  if (swing === 0) {
    return [
      { ink: "shirt", path: SHOULDERS },
      {
        ink: "shirt",
        path: limb(0, -0.8, 0.56, -0.36, 0.2) + limb(0, 0.8, 0.56, 0.36, 0.2),
      },
      { ink: "skin", path: oval(0.68, -0.26, 0.16) + oval(0.68, 0.26, 0.16) },
      { ink: "phone", path: box(0.66, -0.24, 0.34, 0.48, 0.08) },
    ];
  }
  return [
    {
      ink: "legs",
      path: oval(swing * 0.86, -0.36, 0.44, 0.25) + oval(-swing * 0.86, 0.36, 0.44, 0.25),
    },
    { ink: "shirt", path: SHOULDERS },
    {
      ink: "shirt",
      path: limb(0, -0.8, -swing * 0.62, -0.84, 0.19) + limb(0, 0.8, swing * 0.62, 0.84, 0.19),
    },
    {
      ink: "skin",
      path: oval(-swing * 0.78, -0.82, 0.16) + oval(swing * 0.78, 0.82, 0.16),
    },
  ];
}

export const SITTING: Shape[] = [
  { ink: "legs", path: limb(0.1, -0.34, 0.98, -0.38, 0.25) + limb(0.1, 0.34, 0.98, 0.38, 0.25) },
  { ink: "shirt", path: SHOULDERS },
  { ink: "shirt", path: limb(0, -0.8, 0.6, -0.5, 0.2) + limb(0, 0.8, 0.6, 0.5, 0.2) },
  { ink: "skin", path: oval(0.72, -0.42, 0.16) + oval(0.72, 0.42, 0.16) },
];

const FACE: Shape = { ink: "skin", path: oval(0.4, 0, 0.2, 0.3) };

export const HEADS: Shape[][] = [
  [FACE, { ink: "hair", path: oval(0.02, 0, 0.5) }],
  [FACE, { ink: "hair", path: oval(0.04, 0, 0.48) + oval(-0.3, 0, 0.42, 0.44) }],
  [FACE, { ink: "hair", path: oval(0.04, 0, 0.48) + oval(-0.54, 0, 0.24) }],
  [FACE, { ink: "hair", path: oval(0.04, 0, 0.48) + oval(-0.62, 0.02, 0.36, 0.15) }],
  [FACE, { ink: "hair", path: oval(-0.02, 0, 0.62) }],
  [{ ink: "skin", path: oval(0.04, 0, 0.48) }],
  [
    { ink: "hat", path: oval(0.44, 0, 0.32, 0.38) },
    { ink: "band", path: oval(0, 0, 0.5) },
  ],
  [
    { ink: "hat", path: oval(0, 0, 0.78) },
    { ink: "band", path: oval(0, 0, 0.5) },
    { ink: "hat", path: oval(0, 0, 0.42) },
  ],
];

/** Half of the chair's width is 1 here too. Its front is on the right. */
export const CHAIR: Shape[] = [
  {
    ink: "back",
    path: "M.6-1.1H-.5A.5.5 0 0 0-1-.6V.6A.5.5 0 0 0-.5 1.1H.6A.14.14 0 0 0 .74.96V.76H-.4A.18.18 0 0 1-.58.58V-.58A.18.18 0 0 1-.4-.76H.74V-.96A.14.14 0 0 0 .6-1.1Z",
  },
  { ink: "seat", path: box(-0.5, -0.68, 1.5, 1.36, 0.24) },
];

/** A shadow on the floor: from the feet at 0 to the head at 1, and half as wide as it is long. */
export function shadow(swing: number): string {
  const poly = (...points: [along: number, across: number][]) =>
    `M${points.map(([x, y]) => `${n(x)} ${n(y)}`).join("L")}Z`;
  const [leg, arm] = [swing * 0.2, swing * 0.13];
  return [
    poly([0, -0.05 + leg], [0, 0.03 + leg], [0.5, 0.1], [0.5, -0.01]),
    poly([0, -0.03 - leg], [0, 0.05 - leg], [0.5, 0.01], [0.5, -0.1]),
    poly([0.44, -0.11], [0.44, 0.11], [0.8, 0.17], [0.87, 0.06], [0.87, -0.06], [0.8, -0.17]),
    poly([0.82, 0.12], [0.8, 0.18], [0.45, 0.21 - arm], [0.44, 0.15 - arm]),
    poly([0.82, -0.12], [0.8, -0.18], [0.45, -0.21 - arm], [0.44, -0.15 - arm]),
    oval(0.93, 0, 0.09, 0.1),
  ].join("");
}
