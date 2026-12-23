export type SeatState = "F" | "H" | "S";

export interface Counts {
  free: number;
  held: number;
  sold: number;
}

type Listener = (seats: number[], first: boolean) => void;

/** The live state of every seat of one sale. It lives outside React, which would redraw too much. */
export class Seats {
  private states: SeatState[] = [];
  private readonly listeners = new Set<Listener>();
  private readonly statusListeners = new Set<() => void>();
  private counts: Counts = { free: 0, held: 0, sold: 0 };
  private live = false;

  get size() {
    return this.states.length;
  }

  readonly state = (seat: number): SeatState | undefined => this.states[seat - 1];
  readonly isFree = (seat: number) => this.state(seat) === "F";
  readonly getCounts = () => this.counts;
  readonly isLive = () => this.live;

  /** After a reconnect the snapshot is compared, so only real changes are announced. */
  snapshot(states: string) {
    const first = this.states.length === 0;
    const next = states.split("") as SeatState[];
    const changed: number[] = [];
    next.forEach((state, i) => {
      if (state !== this.states[i]) changed.push(i + 1);
    });
    this.states = next;
    this.announce(changed, first);
  }

  change(changes: Record<SeatState, number[]>) {
    const changed: number[] = [];
    for (const state of ["F", "H", "S"] as const) {
      for (const seat of changes[state]) {
        if (this.states[seat - 1] === state) continue;
        this.states[seat - 1] = state;
        changed.push(seat);
      }
    }
    this.announce(changed, false);
  }

  setLive(live: boolean) {
    if (live === this.live) return;
    this.live = live;
    for (const listener of this.statusListeners) listener();
  }

  readonly onChange = (listener: Listener) => {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  };

  /** For counters and the connection status, which React shows. */
  readonly onStatus = (listener: () => void) => {
    this.statusListeners.add(listener);
    return () => {
      this.statusListeners.delete(listener);
    };
  };

  private announce(changed: number[], first: boolean) {
    if (changed.length === 0) return;
    const counts = { F: 0, H: 0, S: 0 };
    for (const state of this.states) counts[state]++;
    this.counts = { free: counts.F, held: counts.H, sold: counts.S };
    for (const listener of this.listeners) listener(changed, first);
    for (const listener of this.statusListeners) listener();
  }
}

/** Follows the live map until closed. The browser reconnects a broken stream, this a refused one. */
export function follow(sale: number, seats: Seats): () => void {
  let source: EventSource;
  let retry: ReturnType<typeof setTimeout> | undefined;
  const open = () => {
    source = new EventSource(`/api/v1/events/${sale}/live`);
    source.addEventListener("snapshot", (event) => {
      seats.snapshot(JSON.parse(event.data).seats);
      seats.setLive(true);
    });
    source.addEventListener("seats", (event) => seats.change(JSON.parse(event.data)));
    source.addEventListener("error", () => {
      seats.setLive(false);
      if (source.readyState === EventSource.CLOSED) retry = setTimeout(open, 2000);
    });
  };
  open();
  return () => {
    clearTimeout(retry);
    source.close();
  };
}
