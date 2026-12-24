import { useEffect, useState } from "react";
import { calm } from "../lib/theme";
import { type Lane, lastAnswer } from "./model";

/** A race takes a few hundred ms, so the replay is slower than life. */
const REPLAY_MS = 4200;

/** A little room after the last answer. */
export const widthInMs = (lanes: Lane[]) => lastAnswer(lanes) * 1.015 || 1;

export const slowdown = (lanes: Lane[]) => Math.max(1, REPLAY_MS / widthInMs(lanes));

/** The moment of the race to show, in ms since its start. Without a replay everything has happened. */
export function useReplay(lanes: Lane[], replaying: boolean, onFinished: () => void): number {
  const [now, setNow] = useState(0);
  const duration = widthInMs(lanes);

  useEffect(() => {
    if (!replaying) return;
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
    return () => {
      cancelAnimationFrame(frame);
      setNow(0);
    };
  }, [replaying, duration, onFinished]);

  return replaying ? now : Number.POSITIVE_INFINITY;
}
