import type { Shot } from "../race/model";

const BASE = "/api/v1";

export interface AuditStatus {
  secondsSinceLastCheck: number;
  checksRun: number;
  eventsChecked: number;
  violations: number;
  blind: boolean;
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
  | { type: "seat"; data: { status: string; version: number; tickets: number } }
  | {
      type: "verdict";
      data: {
        obstacle: string | null;
        newViolations: number;
        eventsChecked: number;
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

export const auditStatus = (signal?: AbortSignal) => get<AuditStatus>("/audit/status", { signal });
export const botReport = (signal?: AbortSignal) => get<BotReport>("/attacks", { signal });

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
