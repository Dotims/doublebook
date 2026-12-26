import {
  type KeyboardEvent,
  type PointerEvent,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
} from "react";
import { money } from "../lib/format";
import { onThemeChange } from "../lib/theme";
import { type Camera, frontOf, type Point, project, type View } from "./camera";
import { FRONT_ROW, type Hall, type Wedge } from "./hall";
import { seatName } from "./names";
import { Scene } from "./Scene";
import type { Seats } from "./seats";

/** The smallest scale at which a finger and a mouse can hit a seat. A finger gets 24 px. */
const FINGER = 28;
const MOUSE = 9;

/** Half of the longest price, half of the letter above it, and a little air. */
const HALF_LABEL = 36;
const HALF_LABEL_HEIGHT = 26;

const ARROWS: Record<string, [number, number]> = {
  ArrowLeft: [-1, 0],
  ArrowRight: [1, 0],
  ArrowUp: [0, 1],
  ArrowDown: [0, -1],
};

interface Cursor {
  seat: number;
  by: "mouse" | "keys";
}

interface Props {
  hall: Hall;
  seats: Seats;
  chosen: ReadonlySet<number>;
  /** Seats this visitor holds or has bought. */
  own: ReadonlySet<number>;
  onToggle: (seat: number) => void;
  /** What covers the map now. */
  covered: Pick<View, "top" | "right" | "bottom">;
  open: boolean;
  onOpen: (open: boolean) => void;
  /** A seat to show, for example one that was found for the visitor. */
  shown: { seat: number } | null;
}

export function SeatMap(props: Props) {
  const { hall, seats, chosen, own, onToggle, covered, open, onOpen, shown } = props;
  const frame = useRef<HTMLDivElement>(null);
  const floorLayer = useRef<HTMLCanvasElement>(null);
  const seatLayer = useRef<HTMLCanvasElement>(null);
  const liveLayer = useRef<HTMLCanvasElement>(null);
  const labels = useRef(new Map<string, HTMLButtonElement>());
  const tip = useRef<HTMLDivElement>(null);
  const scene = useRef<Scene | null>(null);
  /** Where the mouse rests on the map. The keys take over until it moves again. */
  const mouse = useRef<Point | null>(null);
  const [cursor, setCursor] = useState<Cursor | null>(null);

  /** While the seats move, none of them is the one under the mouse. */
  const lookUnderMouse = () => {
    const { current } = scene;
    const seat = mouse.current && !current?.moving ? current?.seatAt(mouse.current) : null;
    setCursor((now) => {
      if (now?.by === "mouse" && now.seat === seat) return now;
      return typeof seat === "number" ? { seat, by: "mouse" } : null;
    });
  };

  const placeTip = () => {
    if (!cursor || !tip.current || !scene.current) return;
    const at = scene.current.above(cursor.seat, tip.current.offsetWidth);
    tip.current.style.transform = `translate(${at.x}px, ${at.y}px)`;
  };

  const onMoved = (camera: Camera, view: View, opened: Wedge | null) => {
    placeSections(labels.current, hall, camera, view, opened);
    placeTip();
    if (mouse.current) lookUnderMouse();
  };
  const onMovedRef = useRef(onMoved);
  onMovedRef.current = onMoved;

  useEffect(() => {
    const [box, floor] = [frame.current, floorLayer.current];
    const [seatCanvas, live] = [seatLayer.current, liveLayer.current];
    if (!box || !floor || !seatCanvas || !live) return;
    const layers = { floor, seats: seatCanvas, live };
    const created = new Scene(hall, seats, layers, (...now) => onMovedRef.current(...now));
    scene.current = created;
    const measure = new ResizeObserver(([entry]) => {
      created.resize(entry.contentRect.width, entry.contentRect.height);
    });
    measure.observe(box);
    const stopTheme = onThemeChange(() => created.repaint());
    document.fonts.ready.then(() => created.repaint());
    return () => {
      measure.disconnect();
      stopTheme();
      created.stop();
      scene.current = null;
    };
  }, [hall, seats]);

  useEffect(() => scene.current?.cover(covered), [covered]);

  useEffect(() => scene.current?.mark(chosen, own), [chosen, own]);

  useEffect(() => scene.current?.point(cursor?.seat ?? null), [cursor]);

  // After every render, because the name of a seat can also change under the mouse.
  useLayoutEffect(placeTip);

  const zoomIn = (wedge: Wedge, seat: number | null, smallest: number) => {
    // "Back" closes the section first, which is what the gesture means on a phone.
    if (!open) window.history.pushState({ section: true }, "");
    onOpen(true);
    scene.current?.openSection(wedge, seat, smallest);
  };

  const zoomInRef = useRef(zoomIn);
  zoomInRef.current = zoomIn;
  useEffect(() => {
    if (shown)
      zoomInRef.current(hall.place(shown.seat).section as Wedge, shown.seat, smallestSeat());
  }, [shown, hall]);

  useEffect(() => {
    if (!open) return;
    const leave = () => {
      onOpen(false);
      setCursor(null);
      scene.current?.showAll();
    };
    window.addEventListener("popstate", leave);
    return () => window.removeEventListener("popstate", leave);
  }, [open, onOpen]);

  const zoomOut = () => window.history.back();

  const gestures = useGestures({
    onHover: (at) => {
      mouse.current = at;
      lookUnderMouse();
      scene.current?.hover((!open && at && scene.current.wedgeAt(at)) || null);
    },
    onDrag: (dx, dy) => {
      if (!open) return;
      mouse.current = null;
      setCursor(null);
      scene.current?.drag(dx, dy);
    },
    onPinch: (ratio) => open && scene.current?.pinch(ratio),
    onPress: (at) => {
      const seat = scene.current?.seatAt(at) ?? null;
      const wedge = scene.current?.wedgeAt(at);
      if (!open || (seat !== null && wedge !== scene.current?.opened())) {
        if (wedge) zoomIn(wedge, seat, smallestSeat());
      } else if (seat !== null) {
        onToggle(seat);
      }
    },
  });

  const keys = (event: KeyboardEvent) => {
    if (event.key === "Escape" && open) {
      zoomOut();
      return;
    }
    if ((event.key === "Enter" || event.key === " ") && cursor) {
      event.preventDefault();
      onToggle(cursor.seat);
      return;
    }
    const arrow = ARROWS[event.key];
    if (!arrow) return;
    event.preventDefault();
    mouse.current = null;
    const [best] = [...hall.wedges].sort((a, b) => b.priceCents - a.priceCents);
    const seat = cursor
      ? hall.step(cursor.seat, ...arrow)
      : best.firstSeat + Math.floor(best.cols / 2);
    setCursor({ seat, by: "keys" });
    zoomIn(hall.place(seat).section as Wedge, seat, smallestSeat());
  };

  const described = cursor && describe(hall, seats, chosen, own, cursor.seat);

  return (
    <div className="map" ref={frame} data-open={open}>
      <div
        className="map-seats"
        data-pointing={cursor !== null}
        role="application"
        aria-label="Seats. Move with the arrow keys, choose with Enter, leave with Escape."
        // biome-ignore lint/a11y/noNoninteractiveTabindex: an application takes the focus
        tabIndex={0}
        {...gestures}
        onKeyDown={keys}
        onBlur={() => setCursor(null)}
      >
        <canvas ref={floorLayer} />
        <canvas ref={seatLayer} />
        <canvas ref={liveLayer} />
      </div>
      {hall.wedges.map((wedge) => (
        <button
          key={wedge.name}
          type="button"
          className="map-section"
          ref={(element) => {
            if (element) labels.current.set(wedge.name, element);
            else labels.current.delete(wedge.name);
          }}
          onClick={() => zoomIn(wedge, null, smallestSeat())}
          onPointerEnter={() => !open && scene.current?.hover(wedge)}
          onPointerLeave={() => scene.current?.hover(null)}
          aria-label={`Open section ${wedge.name}, ${money(wedge.priceCents)} a seat`}
        >
          <span className="big">{wedge.name}</span>
          {money(wedge.priceCents)}
        </button>
      ))}
      {open && (
        <button type="button" className="button quiet map-back" onClick={zoomOut}>
          Show the whole hall
        </button>
      )}
      <div className="map-tip" ref={tip} hidden={!cursor} aria-hidden="true">
        {described}
      </div>
      <p className="visually-hidden" aria-live="assertive">
        {cursor?.by === "keys" && described}
      </p>
    </div>
  );
}

/** The letter of a section stands in front of its first row, wherever the camera is. */
function placeSections(
  labels: ReadonlyMap<string, HTMLElement>,
  hall: Hall,
  camera: Camera,
  view: View,
  opened: Wedge | null,
) {
  const radius = FRONT_ROW - frontOf(camera.scale) / 2 / camera.scale;
  const room = (view.width - view.right) / 2 - HALF_LABEL;
  for (const wedge of hall.wedges) {
    const label = labels.get(wedge.name);
    if (!label) continue;
    let angle = (wedge.left + wedge.right) / 2;
    if (opened === wedge) {
      const turn = room / (camera.scale * radius);
      angle = Math.min(camera.angle + turn, Math.max(camera.angle - turn, angle));
    }
    const at = project({ angle, radius }, camera, view);
    const cut =
      at.x < HALF_LABEL ||
      at.x > view.width - view.right - HALF_LABEL ||
      at.y > view.height - view.bottom - HALF_LABEL_HEIGHT;
    label.style.visibility = opened && cut ? "hidden" : "visible";
    label.style.transform = `translate(${at.x}px, ${at.y}px) translate(-50%, -50%)`;
  }
}

const smallestSeat = () => (matchMedia("(pointer: coarse)").matches ? FINGER : MOUSE);

function describe(
  hall: Hall,
  seats: Seats,
  chosen: ReadonlySet<number>,
  own: ReadonlySet<number>,
  seat: number,
): string {
  const name = seatName(hall, seat);
  if (own.has(seat)) return `${name}, yours`;
  if (chosen.has(seat)) return `${name}, chosen`;
  switch (seats.state(seat)) {
    case "H":
      return `${name}, somebody is deciding`;
    case "S":
      return `${name}, sold`;
    default:
      return `${name}, ${money(hall.place(seat).section.priceCents)}`;
  }
}

interface Gestures {
  onHover: (at: Point | null) => void;
  onDrag: (dx: number, dy: number) => void;
  onPinch: (ratio: number) => void;
  onPress: (at: Point) => void;
}

const distance = (a: Point, b: Point) => Math.hypot(a.x - b.x, a.y - b.y);

/** One pointer drags or presses, two pinch. A press that has moved is a drag. */
function useGestures({ onHover, onDrag, onPinch, onPress }: Gestures) {
  const pointers = useRef(new Map<number, Point>());
  const press = useRef<{ at: Point; moved: boolean } | null>(null);

  const local = (event: PointerEvent): Point => {
    const box = event.currentTarget.getBoundingClientRect();
    return { x: event.clientX - box.left, y: event.clientY - box.top };
  };
  const forget = (event: PointerEvent) => {
    pointers.current.delete(event.pointerId);
    if (pointers.current.size === 0) press.current = null;
  };

  return {
    onPointerDown: (event: PointerEvent) => {
      if (event.button !== 0) return;
      const at = local(event);
      pointers.current.set(event.pointerId, at);
      if (pointers.current.size === 1) press.current = { at, moved: false };
      else if (press.current) press.current.moved = true;
    },
    onPointerMove: (event: PointerEvent) => {
      const at = local(event);
      const before = pointers.current.get(event.pointerId);
      if (!before) {
        if (event.pointerType === "mouse") onHover(at);
        return;
      }
      if (!press.current) return;
      if (!press.current.moved && distance(press.current.at, at) < 7) return;
      if (!press.current.moved) event.currentTarget.setPointerCapture(event.pointerId);
      press.current.moved = true;
      const other = [...pointers.current].find(([id]) => id !== event.pointerId)?.[1];
      if (other) onPinch(distance(other, at) / Math.max(1, distance(other, before)));
      else onDrag(at.x - before.x, at.y - before.y);
      pointers.current.set(event.pointerId, at);
    },
    onPointerUp: (event: PointerEvent) => {
      const pressed = press.current && !press.current.moved && pointers.current.size === 1;
      forget(event);
      if (pressed) onPress(local(event));
    },
    onPointerCancel: forget,
    onPointerLeave: (event: PointerEvent) => event.pointerType === "mouse" && onHover(null),
  };
}
