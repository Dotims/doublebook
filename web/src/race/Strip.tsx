import { type KeyboardEvent, type PointerEvent, useEffect, useRef, useState } from "react";
import { millis } from "../lib/format";
import { calm, colours, onThemeChange } from "../lib/theme";
import { type Lane, lastAnswer, type Outcome, seatGoneAt, ticks } from "./model";

const COLOURS = ["hall", "lane", "muted", "held", "you", "ink"] as const;
type Colours = Record<(typeof COLOURS)[number], string>;

/** A race takes a few hundred ms, so the replay is slower than life. */
const REPLAY_MS = 4200;
const PX_PER_TICK = 84;
/** Half of the widest label on the scale. */
const HALF_TICK = 30;
const ON_THE_WAY = 0.45;

const KEYS: Record<string, number> = {
  ArrowDown: 1,
  ArrowRight: 1,
  ArrowUp: -1,
  ArrowLeft: -1,
  PageDown: 10,
  PageUp: -10,
  Home: Number.NEGATIVE_INFINITY,
  End: Number.POSITIVE_INFINITY,
};

interface Props {
  lanes: Lane[];
  /** Buyers at the start line while there is nothing to draw yet. */
  linedUp: number;
  replaying: boolean;
  onFinished: () => void;
  picked: Outcome | null;
}

/** A little room after the last answer. */
const widthInMs = (lanes: Lane[]) => lastAnswer(lanes) * 1.015 || 1;

export const slowdown = (lanes: Lane[]) => Math.max(1, REPLAY_MS / widthInMs(lanes));

/** Every buyer is a lane, time runs to the right, and the core served them from top to bottom. */
export function Strip({ lanes, linedUp, replaying, onFinished, picked }: Props) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const [palette, setPalette] = useState<Colours | null>(null);
  const [now, setNow] = useState(Number.POSITIVE_INFINITY);
  const [pointed, setPointed] = useState<number | null>(null);

  const duration = widthInMs(lanes);
  const x = (ms: number) => (ms / duration) * size.width;
  const y = (lane: number) => ((lane + 0.5) / lanes.length) * size.height;
  /** Labels stand to the right of their point as long as they fit there. */
  const side = (ms: number, labelWidth: number) =>
    x(ms) + labelWidth > size.width ? "left" : "right";

  useEffect(() => {
    const element = canvas.current;
    if (!element) return;
    const measure = new ResizeObserver(([entry]) => {
      setSize({ width: entry.contentRect.width, height: entry.contentRect.height });
    });
    measure.observe(element);
    const readColours = () => setPalette(colours(element, COLOURS));
    readColours();
    const stopTheme = onThemeChange(readColours);
    return () => {
      measure.disconnect();
      stopTheme();
    };
  }, []);

  useEffect(() => {
    setPointed(null);
    if (!replaying) {
      setNow(Number.POSITIVE_INFINITY);
      return;
    }
    if (calm()) {
      onFinished();
      return;
    }
    const start = performance.now();
    const speed = duration / REPLAY_MS;
    let frame = requestAnimationFrame(function step(time) {
      const shown = Math.max(0, time - start) * Math.min(1, speed);
      setNow(shown);
      if (shown < duration) frame = requestAnimationFrame(step);
      else onFinished();
    });
    return () => cancelAnimationFrame(frame);
  }, [replaying, duration, onFinished]);

  useEffect(() => {
    const context = canvas.current?.getContext("2d");
    if (!context || !palette || size.width === 0) return;
    const density = window.devicePixelRatio || 1;
    setSizeOf(context.canvas, Math.round(size.width * density), Math.round(size.height * density));
    context.setTransform(density, 0, 0, density, 0, 0);
    context.clearRect(0, 0, size.width, size.height);
    if (lanes.length > 0) drawLanes(context, palette, size, lanes, now, picked, pointed);
    else drawStartLine(context, palette, size, linedUp);
  }, [lanes, linedUp, now, palette, picked, pointed, size]);

  const last = lanes.length - 1;
  const pointAt = (event: PointerEvent) => {
    if (last < 0 || now < duration) return;
    const box = event.currentTarget.getBoundingClientRect();
    const lane = Math.floor(((event.clientY - box.top) / box.height) * lanes.length);
    setPointed(Math.min(last, Math.max(0, lane)));
  };
  const pointWithKeys = (event: KeyboardEvent) => {
    const step = KEYS[event.key];
    if (step === undefined || last < 0) return;
    event.preventDefault();
    setPointed((lane) => Math.min(last, Math.max(0, (lane ?? -Math.sign(step)) + step)));
  };

  const gone = seatGoneAt(lanes);
  const winner = lanes.findIndex((lane) => lane.outcome === "won");
  const lane = pointed === null ? null : lanes[pointed];
  const read = lanes[pointed ?? Math.max(0, winner)];

  return (
    <div className="strip">
      <div className="strip-axis" aria-hidden="true">
        {last >= 0 &&
          size.width > 0 &&
          ticks(duration, Math.max(2, Math.floor(size.width / PX_PER_TICK))).map((tick) => (
            <span
              key={tick}
              data-at={tick === 0 ? "start" : x(tick) + HALF_TICK > size.width ? "end" : undefined}
              style={{ left: x(tick) }}
            >
              {tick === 0 ? "start" : millis(tick)}
            </span>
          ))}
      </div>
      <div
        className="strip-bed"
        role="slider"
        tabIndex={read ? 0 : -1}
        aria-label={
          read
            ? `${lanes.length} requests for one seat, in the order in which they were served`
            : `${linedUp} buyers at the start`
        }
        aria-orientation="vertical"
        aria-disabled={!read}
        aria-valuemin={1}
        aria-valuemax={Math.max(1, lanes.length)}
        aria-valuenow={read ? lanes.indexOf(read) + 1 : 1}
        aria-valuetext={
          read &&
          `Buyer ${read.shot.buyer + 1} ${verdictOf(read)}, answer after ${millis(read.end - read.start)}`
        }
        onPointerMove={pointAt}
        onPointerDown={pointAt}
        onPointerLeave={() => setPointed(null)}
        onKeyDown={pointWithKeys}
        onBlur={() => setPointed(null)}
      >
        <canvas ref={canvas} />
        {gone !== null && now >= gone && (
          <div className="strip-gone" style={{ left: x(gone) }}>
            <span data-side={side(gone, 190)}>seat gone after {millis(gone)}</span>
          </div>
        )}
        {winner >= 0 && now >= lanes[winner].end && lane === null && (
          <span
            className="strip-winner"
            data-side={side(lanes[winner].end, 160)}
            style={{ left: x(lanes[winner].end), top: Math.max(10, y(winner)) }}
          >
            buyer {lanes[winner].shot.buyer + 1} has it
          </span>
        )}
        {lane && pointed !== null && (
          <div
            className="strip-tip"
            data-side={side(lane.end, 300)}
            style={{
              left: x(lane.end),
              top: Math.min(size.height - 60, Math.max(50, y(pointed))),
            }}
          >
            <LaneFacts lane={lane} />
          </div>
        )}
      </div>
    </div>
  );
}

function LaneFacts({ lane }: { lane: Lane }) {
  const { look, lock } = lane.shot.phases;
  return (
    <>
      <strong>
        Buyer {lane.shot.buyer + 1} {verdictOf(lane)}
      </strong>
      <dl>
        <dt>On the way to the sale</dt>
        <dd>{millis(lane.core - lane.start)}</dd>
        {look !== undefined && (
          <>
            <dt>Looking at the seat</dt>
            <dd>{millis(look)}</dd>
          </>
        )}
        {lock !== undefined && (
          <>
            <dt>In line for the seat</dt>
            <dd>{millis(lock)}</dd>
          </>
        )}
        <dt>On the way back</dt>
        <dd>{millis(lane.end - lane.done)}</dd>
      </dl>
    </>
  );
}

export function verdictOf(lane: Lane): string {
  switch (lane.outcome) {
    case "won":
      return "got the seat";
    case "waited":
      return "stood in line and lost";
    case "late":
      return "found it taken";
    case "failed":
      return `got no clear answer (${lane.shot.status || lane.shot.code})`;
  }
}

interface Size {
  width: number;
  height: number;
}

/** Setting a size, even the same one, throws the drawing away. */
function setSizeOf(canvas: HTMLCanvasElement, width: number, height: number) {
  if (canvas.width !== width) canvas.width = width;
  if (canvas.height !== height) canvas.height = height;
}

const thickness = (pitch: number) => Math.max(0.8, pitch - Math.min(1.5, pitch * 0.35));

function drawStartLine(
  context: CanvasRenderingContext2D,
  palette: Colours,
  { height }: Size,
  buyers: number,
) {
  const pitch = height / Math.max(1, buyers);
  context.fillStyle = palette.muted;
  for (let i = 0; i < buyers; i++) {
    context.fillRect(0, (i + 0.5) * pitch - thickness(pitch) / 2, 6, thickness(pitch));
  }
}

function drawLanes(
  context: CanvasRenderingContext2D,
  palette: Colours,
  { width, height }: Size,
  lanes: Lane[],
  now: number,
  picked: Outcome | null,
  pointed: number | null,
) {
  const duration = widthInMs(lanes);
  const x = (ms: number) => (Math.min(ms, now) / duration) * width;
  const pitch = height / lanes.length;
  const thick = thickness(pitch);

  const bar = (from: number, to: number, middle: number, size: number, colour: string) => {
    if (now <= from || to <= from) return;
    context.fillStyle = colour;
    context.fillRect(x(from), middle - size / 2, Math.max(0.75, x(to) - x(from)), size);
  };

  const inLine = Math.max(2, thick);
  const draw = (lane: Lane, i: number) => {
    const middle = (i + 0.5) * pitch;
    const visible = picked === null || picked === lane.outcome ? 1 : 0.2;
    const own = lane.outcome === "failed" ? palette.ink : palette.lane;
    context.globalAlpha = visible * ON_THE_WAY;
    bar(lane.start, lane.core, middle, thick, own);
    bar(lane.done, lane.end, middle, thick, own);
    context.globalAlpha = visible;
    bar(lane.core, lane.lineFrom, middle, thick, own);
    bar(lane.lineFrom, lane.lineTo, middle, inLine, palette.held);
    bar(lane.lineTo, lane.done, middle, thick, own);
    if (now >= lane.end) {
      context.fillStyle = palette.muted;
      context.fillRect(x(lane.end) - 1, middle - thick / 2, 2, thick);
    }
  };
  // The few who stood in line are the story, so nothing may cover them.
  lanes.forEach((lane, i) => {
    if (lane.outcome === "late" || lane.outcome === "failed") draw(lane, i);
  });
  lanes.forEach((lane, i) => {
    if (lane.outcome === "waited") draw(lane, i);
  });

  context.globalAlpha = 1;
  lanes.forEach((lane, i) => {
    if (lane.outcome !== "won") return;
    const size = Math.max(5, Math.min(thick + 3, 24));
    const middle = Math.min(height - size / 2, Math.max(size / 2, (i + 0.5) * pitch));
    bar(lane.start, lane.end, middle, size + 4, palette.hall);
    bar(lane.start, lane.end, middle, size, palette.you);
  });

  if (pointed !== null) {
    const lane = lanes[pointed];
    bar(lane.start, lane.end, (pointed + 0.5) * pitch, Math.max(4, thick), palette.ink);
  }

  if (now < duration) {
    context.fillStyle = palette.ink;
    context.fillRect(x(now), 0, 1.5, height);
  }
}
