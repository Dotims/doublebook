import { useEffect, useState } from "react";

/** The latest answer, asked for again while the page is visible. An error keeps the old one. */
export function usePolled<T>(ask: (signal: AbortSignal) => Promise<T>, everyMs: number): T | null {
  const [answer, setAnswer] = useState<T | null>(null);
  useEffect(() => {
    const abort = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    const again = async () => {
      if (!document.hidden) {
        await ask(abort.signal)
          .then(setAnswer)
          .catch(() => {});
      }
      if (!abort.signal.aborted) timer = setTimeout(again, everyMs);
    };
    again();
    return () => {
      abort.abort();
      clearTimeout(timer);
    };
  }, [ask, everyMs]);
  return answer;
}
