import { useEffect } from "react";
import { Link, usePath } from "./lib/router";
import { useTheme } from "./lib/theme";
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

  useEffect(() => {
    document.title = page?.title ?? "doublebook: no such page";
  }, [page]);

  return (
    <>
      <a className="skip" href="#content">
        Skip to the content
      </a>
      <header className="wrap top">
        <Link className="brand" href="/">
          <img src="/seat.svg" alt="" />
          doublebook
        </Link>
        <nav aria-label="Pages">
          {PAGES.map((p) => (
            <Link key={p.path} href={p.path} aria-current={p.path === path ? "page" : undefined}>
              {p.name}
            </Link>
          ))}
        </nav>
        <button
          type="button"
          className="theme"
          onClick={toggleTheme}
          aria-label={theme === "dark" ? "Use the light theme" : "Use the dark theme"}
        >
          <ThemeIcon dark={theme === "dark"} />
        </button>
      </header>
      <main id="content">
        {path === "/" && <RacePage />}
        {path === "/sale" && <SalePage />}
        {!page && (
          <section className="wrap race">
            <h1>There is nothing here</h1>
            <p className="lead">
              <Link href="/">Go to the race for one seat</Link> or{" "}
              <Link href="/sale">look at the hall</Link>.
            </p>
          </section>
        )}
      </main>
      <footer className="wrap foot">
        <p>
          A demonstration. The concert, the tickets and the money are not real. You get a random
          name, nobody asks who you are, and everything is deleted within 3 days.
        </p>
      </footer>
    </>
  );
}

/** A stage lamp: on for the light theme, off for the dark one. */
function ThemeIcon({ dark }: { dark: boolean }) {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
      <path d="M7 3h10l2 9H5z" strokeLinejoin="round" fill={dark ? "none" : "currentColor"} />
      <path d="M7 16l-2 5M12 16v5M17 16l2 5" strokeLinecap="round" opacity={dark ? 0.25 : 1} />
    </svg>
  );
}
