import { type AnchorHTMLAttributes, useSyncExternalStore } from "react";
import { changePage } from "./transition";

let shown = window.location.pathname;

function subscribe(changed: () => void) {
  // The hall keeps its open section in the history too, and that is not another page.
  const moved = () => {
    if (window.location.pathname === shown) return;
    changePage(() => {
      shown = window.location.pathname;
      window.scrollTo(0, 0);
      changed();
    });
  };
  window.addEventListener("popstate", moved);
  return () => window.removeEventListener("popstate", moved);
}

export const usePath = () => useSyncExternalStore(subscribe, () => shown);

interface LinkProps extends AnchorHTMLAttributes<HTMLAnchorElement> {
  href: string;
}

/** A plain link that changes the page without loading it again. */
export function Link({ href, onClick, ...rest }: LinkProps) {
  return (
    <a
      {...rest}
      href={href}
      onClick={(event) => {
        onClick?.(event);
        const plain =
          event.button === 0 && !(event.metaKey || event.ctrlKey || event.shiftKey || event.altKey);
        if (event.defaultPrevented || !plain) return;
        event.preventDefault();
        if (href === window.location.pathname) return;
        window.history.pushState(null, "", href);
        window.dispatchEvent(new PopStateEvent("popstate"));
      }}
    />
  );
}
