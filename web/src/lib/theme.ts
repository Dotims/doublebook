import { useState } from "react";

const KEY = "doublebook.theme";
type Theme = "light" | "dark";

/** The system decides until the visitor does. */
export function useTheme(): [Theme, () => void] {
  const [theme, setTheme] = useState<Theme>(() => {
    const chosen = localStorage.getItem(KEY) as Theme | null;
    return chosen ?? (matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light");
  });
  const toggle = () => {
    const next = theme === "dark" ? "light" : "dark";
    localStorage.setItem(KEY, next);
    document.documentElement.style.colorScheme = next;
    setTheme(next);
    window.dispatchEvent(new Event("themechange"));
  };
  return [theme, toggle];
}

/** Canvas cannot use CSS variables. The colours are registered, so they arrive resolved. */
export function colours<K extends string>(
  element: Element,
  names: readonly K[],
): Record<K, string> {
  const style = getComputedStyle(element);
  return Object.fromEntries(
    names.map((name) => [name, style.getPropertyValue(`--${name}`)]),
  ) as Record<K, string>;
}

/** Whether the floor is dark, whoever has decided that. */
export function isDark(element: Element): boolean {
  const [red] = colours(element, ["ground"]).ground.match(/[\d.]+/g) ?? ["255"];
  return Number(red) < 128;
}

/** Calls back when the colours may have changed. */
export function onThemeChange(changed: () => void): () => void {
  const system = matchMedia("(prefers-color-scheme: dark)");
  system.addEventListener("change", changed);
  window.addEventListener("themechange", changed);
  return () => {
    system.removeEventListener("change", changed);
    window.removeEventListener("themechange", changed);
  };
}

export const calm = () => matchMedia("(prefers-reduced-motion: reduce)").matches;
