export interface Section {
  name: string;
  firstSeat: number;
  rows: number;
  cols: number;
  priceCents: number;
}

/** A section as a part of the ring around the stage. Angles grow to the left, as in geometry. */
export interface Wedge extends Section {
  left: number;
  right: number;
}

export interface Place {
  section: Section;
  row: number;
  col: number;
}

/** Where a seat is, seen from the stage. */
export interface Polar {
  angle: number;
  radius: number;
}

export const FRONT_ROW = 62;
export const ROW_PITCH = 1.05;

const SWEEP = (166 / 180) * Math.PI;
const AISLE = (1.8 / 180) * Math.PI;

/** The hall as a half ring. The dearest section faces the stage, the cheapest are at the ends. */
export class Hall {
  readonly wedges: Wedge[];
  readonly seats: number;
  /** Outer edge of the last row. */
  readonly radius: number;

  constructor(sections: Section[]) {
    const byPrice = [...sections].sort((a, b) => b.priceCents - a.priceCents);
    const leftToRight: Section[] = [];
    byPrice.forEach((section, i) => {
      if (i % 2 === 1) leftToRight.unshift(section);
      else leftToRight.push(section);
    });
    const cols = sections.reduce((sum, section) => sum + section.cols, 0);
    const perSeat = (SWEEP - AISLE * (sections.length - 1)) / cols;
    let left = Math.PI / 2 + SWEEP / 2;
    this.wedges = leftToRight.map((section) => {
      const right = left - section.cols * perSeat;
      const wedge = { ...section, left, right };
      left = right - AISLE;
      return wedge;
    });
    this.seats = sections.reduce((sum, section) => sum + section.rows * section.cols, 0);
    this.radius = FRONT_ROW + Math.max(...sections.map((section) => section.rows)) * ROW_PITCH;
  }

  place(seat: number): Place {
    const section = this.wedges.find(
      (s) => seat >= s.firstSeat && seat < s.firstSeat + s.rows * s.cols,
    );
    if (!section) throw new RangeError(`No seat ${seat}`);
    const index = seat - section.firstSeat;
    return {
      section,
      row: Math.floor(index / section.cols) + 1,
      col: (index % section.cols) + 1,
    };
  }

  /** The middle of a seat. */
  polar(seat: number): Polar {
    const { section, row, col } = this.place(seat);
    const wedge = section as Wedge;
    const perSeat = (wedge.left - wedge.right) / wedge.cols;
    return {
      angle: wedge.left - (col - 0.5) * perSeat,
      radius: FRONT_ROW + (row - 0.5) * ROW_PITCH,
    };
  }

  /** The seat at a point, or null in an aisle and outside the rows. */
  seatAt({ angle, radius }: Polar): number | null {
    const wedge = this.wedges.find((w) => angle <= w.left && angle > w.right);
    const row = Math.floor((radius - FRONT_ROW) / ROW_PITCH);
    if (!wedge || row < 0 || row >= wedge.rows) return null;
    const perSeat = (wedge.left - wedge.right) / wedge.cols;
    const col = Math.min(wedge.cols - 1, Math.floor((wedge.left - angle) / perSeat));
    return wedge.firstSeat + row * wedge.cols + col;
  }

  /** The section in this direction, or the closest one. */
  towards(angle: number): Wedge {
    const off = (wedge: Wedge) => Math.max(0, angle - wedge.left, wedge.right - angle);
    return this.wedges.reduce((best, wedge) => (off(wedge) < off(best) ? wedge : best));
  }

  /** One step with an arrow key. Sideways it crosses the aisle into the next section. */
  step(seat: number, dCol: number, dRow: number): number {
    const { section, row, col } = this.place(seat);
    const newRow = Math.min(section.rows, Math.max(1, row + dRow));
    const newCol = col + dCol;
    if (newCol >= 1 && newCol <= section.cols) {
      return section.firstSeat + (newRow - 1) * section.cols + newCol - 1;
    }
    const neighbour = this.wedges[this.wedges.indexOf(section as Wedge) + dCol];
    if (!neighbour) return seat;
    const edge = dCol > 0 ? 1 : neighbour.cols;
    return neighbour.firstSeat + (Math.min(newRow, neighbour.rows) - 1) * neighbour.cols + edge - 1;
  }

  /** Free seats next to each other in one row, closest to the stage and then to the middle. */
  together(
    count: number,
    isFree: (seat: number) => boolean,
    sectionName: string | null,
  ): number[] | null {
    const sections = [...this.wedges]
      .filter((wedge) => sectionName === null || wedge.name === sectionName)
      .sort((a, b) => b.priceCents - a.priceCents);
    for (const section of sections) {
      for (let row = 0; row < section.rows; row++) {
        const first = section.firstSeat + row * section.cols;
        const middle = (section.cols - count) / 2;
        const starts = Array.from({ length: section.cols - count + 1 }, (_, i) => i).sort(
          (a, b) => Math.abs(a - middle) - Math.abs(b - middle),
        );
        for (const start of starts) {
          const seats = Array.from({ length: count }, (_, i) => first + start + i);
          if (seats.every(isFree)) return seats;
        }
      }
    }
    return null;
  }
}
