import type { Shot } from "../race/model";
import type { Section } from "../sale/hall";

const BASE = "/api/v1";
const SESSION = "doublebook.session";

export interface Session {
  buyerId: string;
  pseudonym: string;
  token: string;
  expiresAt: string;
}

export interface Sale {
  id: number;
  name: string;
  holdTtlSeconds: number;
  seats: number;
  closesAt: string;
}

export interface Hold {
  holdId: string;
  eventId: number;
  seats: number[];
  status: string;
  expiresAt: string;
  serverTime: string;
  /** Null until the hold has been checked out. */
  purchaseId: string | null;
}

export interface Ticket {
  ticketId: string;
  eventId: number;
  seatNo: number;
  status: string;
}

export interface Purchase {
  purchaseId: string;
  status: "PENDING" | "PAID" | "FAILED" | "REFUND_PENDING" | "REFUNDED";
  amountCents: number;
  tickets: Ticket[];
  history: PaymentStep[];
}

export interface PaymentStep {
  at: string;
  what: string;
  cents: number | null;
  /** A provider may report the same thing again and again. */
  times: number;
  /** Which request to the provider this is about, counted from 1. Null for everything else. */
  request: number | null;
}

export interface AuditStatus {
  secondsSinceLastCheck: number;
  checksRun: number;
  eventsChecked: number;
  violations: number;
  blind: boolean;
  /** What the auditor read in the log of requests, or null if it was not given that log. */
  wire: { attempts: number; missing: number } | null;
}

export interface BotReport {
  startedAt: string;
  /** Attacks that ended with a clear result. */
  runs: number;
  attempts: number;
  broken: number;
  /** Attacks that say nothing, because the sale did not answer. */
  unclear: number;
  latest: { name: string; observed: string; outcome: "HELD" | "BROKEN" | "UNCLEAR" }[];
}

export type RaceStep =
  | { type: "start"; data: { event: number; buyers: number } }
  | { type: "shot"; data: Shot }
  | { type: "checkout"; data: { copy: number; status: number; code: string } }
  | { type: "seat"; data: { status: string; version: number; tickets: number | null } }
  | {
      type: "verdict";
      data: {
        obstacle: string | null;
        newViolations: number;
        eventsChecked: number;
        requestsRead: number;
        secondsAfterTheRace: number;
      };
    }
  | { type: "failed"; data: { reason: string } };

/** An answer other than success. Code 0 means there was no answer at all. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
    readonly details: Record<string, unknown> = {},
  ) {
    super(message);
  }
}

interface Options {
  body?: unknown;
  token?: string;
  key?: string;
  signal?: AbortSignal;
}

async function send(method: string, path: string, options: Options = {}): Promise<Response> {
  const headers: Record<string, string> = {};
  if (options.body !== undefined) headers["Content-Type"] = "application/json";
  if (options.token) headers.Authorization = `Bearer ${options.token}`;
  if (options.key) headers["Idempotency-Key"] = options.key;
  let response: Response;
  try {
    response = await fetch(BASE + path, {
      method,
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
    });
  } catch (e) {
    if (options.signal?.aborted) throw e;
    throw new ApiError(0, "NO_ANSWER", "The server did not answer");
  }
  if (response.ok) return response;
  const problem = await response.json().catch(() => ({}));
  throw new ApiError(
    response.status,
    problem.code ?? "UNKNOWN",
    problem.detail ?? `The server answered ${response.status}`,
    problem,
  );
}

async function get<T>(path: string, options?: Options): Promise<T> {
  return (await send("GET", path, options)).json();
}

const TRIES = 7;

/** Whether nobody can say what became of the request. */
export const isUndecided = (e: unknown) =>
  e instanceof ApiError && ["NO_ANSWER", "NOT_READY", "UNAVAILABLE"].includes(e.code);

/** What is undecided is asked again with the same key, so it can never buy twice. */
async function write<T>(path: string, options: Options, onSilence?: () => void): Promise<T> {
  const key = options.key ?? crypto.randomUUID();
  for (let attempt = 1; ; attempt++) {
    try {
      return await (await send("POST", path, { ...options, key })).json();
    } catch (e) {
      if (!isUndecided(e) || attempt === TRIES) throw e;
      onSilence?.();
      await new Promise((resolve) => setTimeout(resolve, Math.min(250 * 2 ** attempt, 4000)));
    }
  }
}

/** A session is created with the first purchase, not for everybody who only looks. */
export const knownVisitor = () => localStorage.getItem(SESSION) !== null;

export async function session(): Promise<Session> {
  const stored = localStorage.getItem(SESSION);
  if (stored) {
    const known: Session = JSON.parse(stored);
    if (Date.parse(known.expiresAt) - Date.now() > 60_000) return known;
  }
  const created: Session = await (await send("POST", "/sessions")).json();
  localStorage.setItem(SESSION, JSON.stringify(created));
  return created;
}

/** Old visitors are deleted every day, so a token can stop working before it expires. */
async function asVisitor<T>(call: (token: string) => Promise<T>): Promise<T> {
  try {
    return await call((await session()).token);
  } catch (e) {
    if (!(e instanceof ApiError && e.status === 401)) throw e;
    localStorage.removeItem(SESSION);
    return call((await session()).token);
  }
}

export const sales = () => get<Sale[]>("/events");
export const layout = (sale: number) => get<Section[]>(`/events/${sale}/layout`);
export const auditStatus = (signal?: AbortSignal) => get<AuditStatus>("/audit/status", { signal });
export const botReport = (signal?: AbortSignal) => get<BotReport>("/attacks", { signal });

export const holdSeats = (sale: number, seats: number[], key: string, onSilence: () => void) =>
  asVisitor((token) =>
    write<Hold>(`/events/${sale}/holds`, { token, key, body: { seats } }, onSilence),
  );

export const checkout = (hold: string, card: string, onSilence: () => void) =>
  asVisitor((token) =>
    write<Purchase>(`/holds/${hold}/checkout`, { token, body: { card } }, onSilence),
  );

export const purchase = (id: string, signal?: AbortSignal) =>
  asVisitor((token) => get<Purchase>(`/purchases/${id}`, { token, signal }));

export const release = (hold: string) =>
  asVisitor((token) => send("DELETE", `/holds/${hold}`, { token }));

export const currentHold = (hold: string) =>
  asVisitor((token) => get<Hold>(`/holds/${hold}`, { token }));

export const tickets = () => asVisitor((token) => get<Ticket[]>("/tickets", { token }));

export const lastRace = async (signal: AbortSignal): Promise<RaceStep[]> => {
  const text = await (await send("GET", "/attacks/last-race", { signal })).text();
  return text.split("\n").filter(Boolean).map(parse);
};

/** Yields every step of a race as soon as the server has sent it. */
export async function* race(buyers: number, signal: AbortSignal): AsyncGenerator<RaceStep> {
  const response = await send("POST", "/attacks/race-one-seat", { body: { buyers }, signal });
  if (!response.body) return;
  let rest = "";
  for await (const chunk of response.body.pipeThrough(new TextDecoderStream())) {
    const lines = (rest + chunk).split("\n");
    rest = lines.pop() ?? "";
    for (const line of lines) yield parse(line);
  }
}

function parse(line: string): RaceStep {
  return JSON.parse(line);
}
