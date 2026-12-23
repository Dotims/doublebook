import { afterEach, expect, test, vi } from "vitest";
import type { Purchase } from "../lib/api";
import { isOpen, told, watch, whyRefunded } from "./purchase";

afterEach(() => {
  vi.useRealTimers();
});

const purchase = (status: Purchase["status"], taken: number | null): Purchase => ({
  purchaseId: "p",
  status,
  amountCents: 34_000,
  tickets: [],
  history: [
    { at: "2026-01-01T10:00:00Z", what: "REFUND_PENDING", cents: taken, times: 1, request: null },
  ],
});

test("a step says who speaks, how much and how often", () => {
  const say = (what: string, cents: number | null, times = 1) =>
    told(
      { at: "2026-01-01T10:00:00Z", what, cents, times, request: times > 1 ? null : 1 },
      34_000,
      1,
    );
  expect(say("PENDING", 34_000)).toBe("Sale asks for €340");
  expect(say("ANSWER_CAPTURED", 17_000)).toBe("Provider answers: took €170 of €340");
  expect(say("NOTICE_CAPTURED", 34_000, 5)).toBe("Provider's notice, 5 times: took €340");
  expect(say("ANSWER_REFUNDED", 17_000)).toBe("Provider answers: sent €170 back");
  expect(say("NO_ANSWER", null, 3)).toBe("3 requests got no answer");
  expect(say("ANSWER_ERROR", null, 2)).toBe("Provider answers with an error, 2 times");
});

test("more than one request to the provider are told apart by their numbers", () => {
  const say = (what: string, request: number | null) =>
    told({ at: "2026-01-01T10:00:00Z", what, cents: 34_000, times: 1, request }, 34_000, 2);
  expect(say("PENDING", null)).toBe("Sale asks for €340");
  expect(say("NOTICE_CAPTURED", null)).toBe("Provider's notice: took €340");
  expect(say("ANSWER_CAPTURED", 2)).toBe("Answer to request 2: took €340");
  expect(say("ANSWER_ERROR", 1)).toBe("Answer to request 1: an error");
  expect(say("NO_ANSWER", 1)).toBe("Request 1 got no answer");
});

test("a step that this page does not know is shown as it is", () => {
  const at = "2026-01-01T10:00:00Z";
  const step = { at, what: "NOTICE_DISPUTED", cents: null, times: 1, request: null };
  expect(told(step, 34_000, 1)).toBe("NOTICE_DISPUTED");
});

test("a refund is explained by what the provider took", () => {
  expect(whyRefunded(purchase("REFUNDED", 17_000))).toContain("took €170 of €340");
  expect(whyRefunded(purchase("REFUNDED", 34_000))).toContain("belonged to somebody else");
});

test("a purchase is open until the money has settled", () => {
  expect(isOpen(purchase("PENDING", null))).toBe(true);
  expect(isOpen(purchase("REFUND_PENDING", 17_000))).toBe(true);
  expect(isOpen(purchase("PAID", null))).toBe(false);
});

/** Every state that a page sees when the sale gives these answers. Null stands for no answer. */
async function seen(answers: (Purchase["status"] | null)[], leaveAfter = Number.POSITIVE_INFINITY) {
  vi.useFakeTimers();
  const abort = new AbortController();
  const states: string[] = [];
  const look = async () => {
    const answer = answers.length > 1 ? answers.shift() : answers[0];
    if (!answer) throw new Error("offline");
    return purchase(answer, null);
  };
  const watching = (async () => {
    for await (const latest of watch(look, abort.signal)) {
      states.push(latest.status);
      if (states.length === leaveAfter) abort.abort();
    }
  })();
  await vi.runAllTimersAsync();
  await watching;
  return states;
}

test("a purchase is followed to its end and a little longer", async () => {
  expect(await seen(["PENDING", null, "PENDING", "PAID"])).toEqual([
    "PENDING",
    "PENDING",
    ...Array(5).fill("PAID"),
  ]);
});

test("nobody asks about a purchase after the visitor has left it", async () => {
  expect(await seen(["PENDING"], 3)).toEqual(["PENDING", "PENDING", "PENDING"]);
});
