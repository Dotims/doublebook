import { type MouseEvent, useEffect } from "react";
import { Link, usePath } from "./lib/router";
import { useTheme } from "./lib/theme";
import { changeLights } from "./lib/transition";
import { NotFound } from "./NotFound";
import { RacePage } from "./race/RacePage";
import { SalePage } from "./sale/SalePage";

const PAGES = [
  { path: "/", name: "Break it", title: "doublebook: try to sell one seat twice" },
  { path: "/sale", name: "Buy a seat", title: "doublebook: buy a seat" },
];

export function App() {
  const path = usePath();
  const [theme, toggleTheme] = useTheme();
  const page = PAGES.find((p) => p.path === path);
  const lightsUp = theme === "light";

  useEffect(() => {
    document.title = page?.title ?? "doublebook: no such page";
  }, [page]);

  const switchLights = (event: MouseEvent) =>
    changeLights(!lightsUp, lampOf(event.currentTarget), toggleTheme);

  return (
    <>
      <a className="skip" href="#content">
        Skip to the content
      </a>
      <header className="top">
        <Link className="brand" href="/">
          <img src="/seat.svg" alt="" width="28" height="26" />
          doublebook
        </Link>
        <nav aria-label="Pages">
          {PAGES.map((p) => (
            <Link key={p.path} href={p.path} aria-current={p.path === path ? "page" : undefined}>
              {p.name}
            </Link>
          ))}
        </nav>
        <button type="button" className="lights" onClick={switchLights} aria-pressed={lightsUp}>
          <StageLamp />
          <span>House lights</span>
        </button>
      </header>
      <main id="content">
        {path === "/" && <RacePage />}
        {path === "/sale" && <SalePage />}
        {!page && <NotFound />}
      </main>
      <footer className="foot">
        <p>
          A demonstration. The concert, the tickets and the money are not real. You get a random
          name, nobody asks who you are, and everything is deleted within 3 days.
        </p>
      </footer>
    </>
  );
}

/** The light around the chair if it is on the screen, or else the switch. */
function lampOf(button: Element) {
  const pool = document.querySelector(".arena-light")?.getBoundingClientRect();
  const visible = pool && pool.top > 0 && pool.bottom < window.innerHeight;
  const { x, y, width, height } = visible ? pool : button.getBoundingClientRect();
  const radius = visible ? Math.min(width, height) / 2 : 0;
  return { x: x + width / 2, y: y + height / 2, radius };
}

function StageLamp() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path className="beam" d="M6 13.2h12l4.2 9.6H1.8z" />
      <path d="M11 0h2v3h3l2.5 9h-13L8 3h3z" />
    </svg>
  );
}
