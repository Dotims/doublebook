import { type RefObject, useEffect, useRef } from "react";
import { Crowd } from "../crowd/Crowd";
import { onThemeChange } from "../lib/theme";

interface Props {
  /** Filled when the floor has a size. */
  crowd: RefObject<Crowd | null>;
  /** What a visitor would see there. */
  label: string;
}

/** The floor under the first screen, and the 2 places on it that the layout of the page decides. */
export function Arena({ crowd, label }: Props) {
  const area = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const letters = useRef<HTMLDivElement>(null);
  const light = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const floor = canvas.current;
    if (!floor) return;
    const people = new Crowd(floor);
    crowd.current = people;
    const measure = () => {
      const all = floor.getBoundingClientRect();
      const [zone, text, lamp] = [area, letters, light].map((ref) =>
        ref.current?.getBoundingClientRect(),
      );
      if (!zone || !text || !lamp || all.width === 0) return;
      const radius = Math.min(lamp.width, lamp.height) / 2;
      people.layout({
        width: all.width,
        height: all.height,
        top: zone.top - all.y,
        bottom: zone.bottom - all.y,
        letters: {
          x: text.x - all.x,
          y: text.y - all.y,
          width: text.width,
          height: text.height,
        },
        lamp: {
          x: lamp.x - all.x + lamp.width / 2,
          y: lamp.y - all.y + lamp.height / 2,
          radius,
        },
      });
    };
    const resized = new ResizeObserver(measure);
    resized.observe(floor);
    const seen = new IntersectionObserver(([entry]) => people.show(entry.isIntersecting));
    seen.observe(floor);
    const stopTheme = onThemeChange(() => people.repaint());
    const point = (event: PointerEvent) => {
      const all = floor.getBoundingClientRect();
      people.point({ x: event.clientX - all.x, y: event.clientY - all.y });
    };
    window.addEventListener("pointermove", point, { passive: true });
    return () => {
      window.removeEventListener("pointermove", point);
      stopTheme();
      seen.disconnect();
      resized.disconnect();
      people.stop();
      crowd.current = null;
    };
  }, [crowd]);

  return (
    <div className="arena" role="img" aria-label={label} ref={area}>
      <canvas ref={canvas} />
      <div className="arena-letters" ref={letters} />
      <div className="arena-light" ref={light} />
    </div>
  );
}
