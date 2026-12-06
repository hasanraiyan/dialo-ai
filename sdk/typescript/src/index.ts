import createClient from "openapi-fetch";
import type { components, paths } from "./schema.js";

export type { components, paths } from "./schema.js";
export {
  DialoMediaStream,
  MEDIA_FRAME_BYTES,
  MEDIA_FRAME_DURATION_MS,
  MEDIA_SAMPLE_RATE,
  encodeMediaFrames,
  parseMediaEvent,
  pcmFromWav,
  type EncodeMediaOptions,
  type MediaErrorCode,
  type MediaSocketLike,
  type MediaStopReason,
  type ParsedMediaEvent,
} from "./media.js";
export type Call = components["schemas"]["PublicCall"];
export type CallInput = components["schemas"]["CallInput"];
export type PlayInput = components["schemas"]["PlayInput"];
export type CallPage = components["schemas"]["CallPage"];
export type CallEvent = components["schemas"]["PublicEvent"];
export type Device = components["schemas"]["DeviceSummaryOut"];

export interface DialoOptions {
  apiKey: string;
  /** API origin, with an optional reverse proxy path prefix. */
  baseUrl: string;
  timeoutMs?: number;
  maxRetries?: number;
  fetch?: typeof globalThis.fetch;
}

export interface RequestOptions {
  signal?: AbortSignal;
}

export interface CreateOptions extends RequestOptions {
  idempotencyKey?: string;
}

export interface WaitOptions extends RequestOptions {
  timeoutMs?: number;
  pollIntervalMs?: number;
}

type CallListOptions = RequestOptions & { limit?: number; before?: string };
type EventListOptions = RequestOptions & { limit?: number; after?: string };
type ApiResponse<T> = { response: Response; data?: T; error?: unknown };

export class DialoApiError extends Error {
  readonly status: number;
  readonly code?: string;
  readonly requestId?: string;

  constructor(response: Response, payload: unknown) {
    const envelope = payload as Partial<components["schemas"]["ErrorEnvelope"]> | null;
    const detail = envelope?.error;
    super(detail?.message || `Dialo API request failed (HTTP ${response.status})`);
    this.name = "DialoApiError";
    this.status = response.status;
    this.code = detail?.code;
    this.requestId = detail?.request_id ?? undefined;
  }
}

export class DialoTimeoutError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "DialoTimeoutError";
  }
}

function result<T>(response: ApiResponse<T>): T {
  if (!response.response.ok || response.data === undefined) {
    throw new DialoApiError(response.response, response.error);
  }
  return response.data;
}

function duration(value: number, name: string): number {
  if (!Number.isInteger(value) || value < 1 || value > 2_147_483_647) {
    throw new RangeError(`${name} must be a positive integer in milliseconds`);
  }
  return value;
}

function delay(milliseconds: number, signal: AbortSignal): Promise<void> {
  signal.throwIfAborted();
  return new Promise((resolve, reject) => {
    const onAbort = () => {
      clearTimeout(timer);
      reject(signal.reason);
    };
    const timer = setTimeout(() => {
      signal.removeEventListener("abort", onAbort);
      resolve();
    }, milliseconds);
    signal.addEventListener("abort", onAbort, { once: true });
  });
}

function abortReason(caller: AbortSignal, timeout: AbortSignal, message: string): void {
  caller.throwIfAborted();
  if (timeout.aborted) throw new DialoTimeoutError(message);
}

function retryDelay(response: Response | undefined, attempt: number): number {
  const value = response?.headers.get("Retry-After");
  if (value) {
    const seconds = /^\d+$/.test(value) ? Number(value) : NaN;
    const milliseconds = Number.isNaN(seconds) ? Date.parse(value) - Date.now() : seconds * 1000;
    if (Number.isFinite(milliseconds)) return Math.min(Math.max(0, milliseconds), 2_147_483_647);
  }
  return 100 * 2 ** attempt;
}

function makeFetch(send: typeof globalThis.fetch, timeoutMs: number, maxRetries: number) {
  return async (request: Request): Promise<Response> => {
    const timeout = AbortSignal.timeout(timeoutMs);
    const signal = AbortSignal.any([request.signal, timeout]);
    const retryable = request.method === "GET" || request.headers.has("Idempotency-Key");
    const retries = retryable ? maxRetries : 0;
    try {
      for (let attempt = 0; ; attempt += 1) {
        let response: Response | undefined;
        try {
          response = await send(request.clone(), { signal, redirect: "error" });
        } catch (error) {
          signal.throwIfAborted();
          if (attempt === retries || !(error instanceof TypeError)) throw error;
        }
        if (response) {
          if (attempt === retries || ![429, 502, 503, 504].includes(response.status)) {
            if (response.body === null) return response;
            return new Response(await response.arrayBuffer(), {
              status: response.status,
              statusText: response.statusText,
              headers: response.headers,
            });
          }
          await response.body?.cancel();
        }
        await delay(retryDelay(response, attempt), signal);
      }
    } catch (error) {
      abortReason(request.signal, timeout, "Dialo API request timed out");
      throw error;
    }
  };
}

function apiBaseUrl(value: string): string {
  const url = new URL(value);
  const local = ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname);
  if (
    (url.protocol !== "https:" && !(local && url.protocol === "http:"))
    || url.username || url.password || url.search || url.hash
  ) {
    throw new TypeError("baseUrl must be an HTTPS API origin or a loopback HTTP origin");
  }
  return url.href.replace(/\/$/, "");
}

/** Server-side client for one Dialo project API key. */
export class Dialo {
  private readonly client;

  constructor(options: DialoOptions) {
    if (!options.apiKey.trim()) throw new TypeError("apiKey is required");
    const timeoutMs = duration(options.timeoutMs ?? 10_000, "timeoutMs");
    const maxRetries = options.maxRetries ?? 2;
    if (!Number.isInteger(maxRetries) || maxRetries < 0 || maxRetries > 5) {
      throw new RangeError("maxRetries must be an integer between 0 and 5");
    }

    this.client = createClient<paths>({
      baseUrl: apiBaseUrl(options.baseUrl),
      headers: { Authorization: `Bearer ${options.apiKey}` },
      fetch: makeFetch(options.fetch ?? globalThis.fetch, timeoutMs, maxRetries),
    });
  }

  readonly devices = {
    list: async (options: RequestOptions = {}) =>
      result(await this.client.GET("/api/v1/devices", { signal: options.signal })),
    get: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.GET("/api/v1/devices/{device_id}", {
        ...options, params: { path: { device_id: id } },
      })),
    status: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.GET("/api/v1/devices/{device_id}/status", {
        ...options, params: { path: { device_id: id } },
      })),
    capabilities: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.GET("/api/v1/devices/{device_id}/capabilities", {
        ...options, params: { path: { device_id: id } },
      })),
    sims: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.GET("/api/v1/devices/{device_id}/sims", {
        ...options, params: { path: { device_id: id } },
      })),
  };

  readonly calls = {
    create: async (input: CallInput, options: CreateOptions = {}) => {
      const key = options.idempotencyKey ?? crypto.randomUUID();
      if (!key.trim() || key.length > 128) {
        throw new RangeError("idempotencyKey must contain 1 to 128 characters");
      }
      return result(await this.client.POST("/api/v1/calls", {
        body: input,
        headers: { "Idempotency-Key": key },
        signal: options.signal,
      }));
    },
    get: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.GET("/api/v1/calls/{call_id}", {
        ...options, params: { path: { call_id: id } },
      })),
    list: (options: CallListOptions = {}) => this.listCalls(options),
    iterate: (options: CallListOptions = {}) => this.iterateCalls(options),
    events: async (id: string, { limit, after, signal }: EventListOptions = {}) =>
      result(await this.client.GET("/api/v1/calls/{call_id}/events", {
        signal, params: { path: { call_id: id }, query: { limit, after } },
      })),
    cancel: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.POST("/api/v1/calls/{call_id}/cancel", {
        ...options, params: { path: { call_id: id } },
      })),
    hangup: async (id: string, options: RequestOptions = {}) =>
      result(await this.client.POST("/api/v1/calls/{call_id}/hangup", {
        ...options, params: { path: { call_id: id } },
      })),
    play: async (id: string, input: PlayInput, options: RequestOptions = {}) =>
      result(await this.client.POST("/api/v1/calls/{call_id}/play", {
        ...options,
        params: { path: { call_id: id } },
        body: input,
      })),
    wait: async (id: string, options: WaitOptions = {}): Promise<Call> => {
      const timeout = AbortSignal.timeout(duration(options.timeoutMs ?? 300_000, "timeoutMs"));
      const interval = duration(options.pollIntervalMs ?? 1_000, "pollIntervalMs");
      const signal = options.signal ? AbortSignal.any([options.signal, timeout]) : timeout;
      try {
        while (true) {
          signal.throwIfAborted();
          const call = await this.calls.get(id, { signal });
          if (call.terminal) return call;
          await delay(interval, signal);
        }
      } catch (error) {
        options.signal?.throwIfAborted();
        if (timeout.aborted) throw new DialoTimeoutError("Timed out waiting for the call to finish");
        throw error;
      }
    },
  };

  private async listCalls({ limit, before, signal }: CallListOptions): Promise<CallPage> {
    return result(await this.client.GET("/api/v1/calls", {
      signal, params: { query: { limit, before } },
    }));
  }

  private async *iterateCalls(options: CallListOptions): AsyncGenerator<Call> {
    let before = options.before;
    while (true) {
      const page = await this.listCalls({ ...options, before });
      yield* page.calls;
      if (!page.next_cursor || page.next_cursor === before) return;
      before = page.next_cursor;
    }
  }
}
