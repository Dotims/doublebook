import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { ApiError, holdSeats } from "./api";

const HOLD = { holdId: "h1", seats: [1, 2] };

/** What was asked, as the key of each request for seats. */
let keys: (string | undefined)[];

function answers(...all: (Response | Error)[]) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init: RequestInit) => {
      if (url.endsWith("/sessions")) {
        return Response.json({ token: "t", expiresAt: "2999-01-01T00:00:00Z" }, { status: 201 });
      }
      keys.push((init.headers as Record<string, string>)["Idempotency-Key"]);
      const answer = all.shift();
      if (!answer || answer instanceof Error) throw answer;
      return answer;
    }),
  );
}

const problem = (status: number, code: string) => Response.json({ code }, { status });

beforeEach(() => {
  vi.useFakeTimers();
  keys = [];
  const stored = new Map<string, string>();
  vi.stubGlobal("localStorage", {
    getItem: (name: string) => stored.get(name) ?? null,
    setItem: (name: string, value: string) => stored.set(name, value),
    removeItem: (name: string) => stored.delete(name),
  });
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

test("a request without a decision is asked again with the same key", async () => {
  answers(
    new TypeError("connection lost"),
    problem(502, "NO_ANSWER"),
    problem(503, "UNAVAILABLE"),
    Response.json(HOLD, { status: 201 }),
  );
  const silences = vi.fn();

  const hold = holdSeats(7, [1, 2], "key-1", silences);
  await vi.runAllTimersAsync();

  expect(await hold).toEqual(HOLD);
  expect(keys).toEqual(["key-1", "key-1", "key-1", "key-1"]);
  expect(silences).toHaveBeenCalledTimes(3);
});

test("a refusal is final", async () => {
  answers(problem(409, "SEATS_TAKEN"));
  const silences = vi.fn();

  await expect(holdSeats(7, [1, 2], "key-1", silences)).rejects.toBeInstanceOf(ApiError);

  expect(keys).toHaveLength(1);
  expect(silences).not.toHaveBeenCalled();
});

test("nobody waits for a sale that stays silent for ever", async () => {
  answers();

  const hold = holdSeats(7, [1, 2], "key-1", () => {});
  const end = expect(hold).rejects.toMatchObject({ code: "NO_ANSWER" });
  await vi.runAllTimersAsync();

  await end;
  expect(keys).toHaveLength(7);
});
