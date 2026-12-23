import type { PaymentStep, Purchase } from "../lib/api";
import { money, plural } from "../lib/format";

/** The test cards of the payment provider, by what it does with them. */
export const CARDS = {
  ok: "works as it should",
  declined: "declines the card",
  slow: "needs 2 seconds",
  hangs: "takes the money and lets the first request hang",
  errors: "takes the money and reports an error",
  silent: "takes the money and tells nobody",
  repeats: "reports the payment 5 times at once",
  reorders: "reports in the wrong order",
  underpays: "takes only half of the money",
};

export type Card = keyof typeof CARDS;

/** The provider has not decided yet, or money is still on its way back. */
export const isOpen = (purchase: Purchase) => purchase.status.endsWith("PENDING");

/** An answer belongs to a request of the sale. A notice comes by itself, at any time or never. */
const TOLD: Record<string, string> = {
  PENDING: "Sale asks for MONEY",
  ANSWER_PROCESSING: "Provider answers: not decided yet",
  ANSWER_CAPTURED: "Provider answers: took PART",
  ANSWER_FAILED: "Provider answers: card declined",
  ANSWER_REFUSED: "Provider answers: request refused",
  ANSWER_CANCELED: "Provider answers: payment stopped",
  ANSWER_REFUNDED: "Provider answers: sent MONEY back",
  ANSWER_UNKNOWN: "Provider answers: no such payment",
  ANSWER_ERROR: "Provider answers with an error",
  NOTICE_PROCESSING: "Provider's notice: payment begun",
  NOTICE_CAPTURED: "Provider's notice: took PART",
  NOTICE_FAILED: "Provider's notice: payment failed",
  NOTICE_CANCELED: "Provider's notice: payment stopped",
  NOTICE_REFUNDED: "Provider's notice: sent MONEY back",
  PAID: "Sale writes the tickets",
  DECLINED: "Sale lets the seats go",
  CANCELED: "Sale lets the seats go",
  REFUND_PENDING: "Sale wants MONEY sent back",
  REFUNDED: "Sale closes the purchase",
};

/**
 * @param price what the seats cost, because a provider may take only a part of it
 * @param asked how often the sale has asked. More than one request, and they need numbers: the
 *   second one is often answered while the first one still waits
 */
export function told(step: PaymentStep, price: number, asked: number): string {
  if (step.what === "NO_ANSWER") {
    return step.times === 1
      ? `Request ${step.request} got no answer`
      : `${step.times} requests got no answer`;
  }
  const sum = step.cents === null ? "the money" : money(step.cents);
  const part = step.cents !== null && step.cents < price ? `${sum} of ${money(price)}` : sum;
  const text = (TOLD[step.what] ?? step.what).replace("PART", part).replace("MONEY", sum);
  if (step.times === 1) {
    return asked > 1 && step.request !== null
      ? text.replace(/^Provider answers(:| with)/, `Answer to request ${step.request}:`)
      : text;
  }
  const often = plural(step.times, "time");
  return text.includes(":") ? text.replace(":", `, ${often}:`) : `${text}, ${often}`;
}

/** Why money that was taken did not pay for the seats. */
export function whyRefunded(purchase: Purchase): string {
  const taken = purchase.history.find((step) => step.what === "REFUND_PENDING")?.cents ?? 0;
  return taken < purchase.amountCents
    ? `The provider took ${money(taken)} of ${money(purchase.amountCents)}, and that does not pay for the seats.`
    : "The money came when the seats already belonged to somebody else.";
}

/** Every state of a purchase until it is over, and a little longer: late reports still count. */
export async function* watch(
  look: () => Promise<Purchase>,
  signal: AbortSignal,
): AsyncGenerator<Purchase> {
  let looksAfterTheEnd = 0;
  for (let looks = 0; looksAfterTheEnd < 5; looks++) {
    const pause = looksAfterTheEnd > 0 ? 1000 : Math.min(300 + 50 * looks, 2000);
    await new Promise((resolve) => setTimeout(resolve, pause));
    if (signal.aborted) return;
    const latest = await look().catch(() => null);
    if (signal.aborted) return;
    if (!latest) continue;
    yield latest;
    if (!isOpen(latest)) looksAfterTheEnd++;
  }
}
