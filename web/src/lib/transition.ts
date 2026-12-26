import { flushSync } from "react-dom";
import { calm } from "./theme";

interface Circle {
  x: number;
  y: number;
  radius: number;
}

/** Shows a change of the whole page as one movement, where the browser can do that. */
function change(kind: string, update: () => void): ViewTransition | null {
  if (!("startViewTransition" in document) || calm()) {
    update();
    return null;
  }
  const root = document.documentElement;
  root.dataset.change = kind;
  const moving = document.startViewTransition(() => flushSync(update));
  moving.finished.finally(() => delete root.dataset.change);
  return moving;
}

export const changePage = (update: () => void) => change("page", update);

/** The light grows out of a circle on the floor, or draws back into it. */
export function changeLights(up: boolean, circle: Circle, update: () => void) {
  const moving = change(up ? "lights-up" : "lights-down", update);
  const { x, y, radius } = circle;
  const far = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
  const small = { clipPath: `circle(${radius}px at ${x}px ${y}px)` };
  const large = { clipPath: `circle(${far}px at ${x}px ${y}px)` };
  // A second change skips the first one, and then there is nothing to move.
  moving?.ready
    .then(() => {
      document.documentElement.animate(up ? [small, large] : [large, small], {
        duration: 720,
        easing: "cubic-bezier(0.65, 0, 0.15, 1)",
        fill: "both",
        pseudoElement: `::view-transition-${up ? "new" : "old"}(root)`,
      });
    })
    .catch(() => {});
}
