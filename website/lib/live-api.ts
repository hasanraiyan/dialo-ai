export interface Profile {
  id: string;
  display_name: string | null;
  email: string | null;
  picture_url: string | null;
  role: "user" | "admin" | "super_admin";
  status: "active" | "suspended" | "deleted";
}

interface Tokens {
  access_token: string;
  session_id: string;
}

export class ApiError extends Error {
  constructor(readonly status: number, readonly requestId?: string) {
    const messages: Record<number, string> = {
      0: "Could not reach Dialo Cloud. Check your connection and try again.",
      401: "Your session is unavailable. Sign in again.",
      403: "Your account does not have access to this operation.",
      404: "This record is unavailable.",
      409: "The record changed or the operation conflicts with its current state. Reload it before trying again.",
      422: "Dialo Cloud rejected the submitted values.",
      429: "Too many requests. Try again shortly.",
    };
    super((messages[status] ?? "Dialo Cloud is temporarily unavailable.") +
      (requestId ? ` Request ID: ${requestId}` : ""));
  }
}

export function apiMessage(error: unknown) {
  return error instanceof ApiError ? error.message : "The operation could not be completed.";
}

export function queryString(values: Record<string, string | number | undefined>) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(values)) {
    if (value !== undefined && value !== "") query.set(key, String(value));
  }
  return query.size ? `?${query}` : "";
}

export function credits(value: string) {
  const amount = BigInt(value);
  const absolute = amount < BigInt(0) ? -amount : amount;
  const fraction = String(absolute % BigInt(1_000_000)).padStart(6, "0").replace(/0+$/, "");
  return `${amount < BigInt(0) ? "-" : ""}${(absolute / BigInt(1_000_000)).toLocaleString()}${fraction ? "." + fraction : ""}`;
}

interface RequestOptions {
  method?: string;
  body?: unknown;
  signal?: AbortSignal;
}

export class LiveApi {
  private tokens: Tokens | null = null;
  private rotation: Promise<void> | null = null;
  private refreshBlocked = false;
  private epoch = 0;

  constructor(private readonly origin: string, private readonly expired: () => void) {}

  get sessionId() {
    return this.tokens?.session_id;
  }

  clear() {
    this.epoch++;
    this.tokens = null;
    this.refreshBlocked = true;
    this.expired();
  }

  private async send<T>(path: string, options: RequestOptions, cookie = false, token?: string): Promise<T> {
    const method = options.method ?? "GET";
    const headers = new Headers();
    if (method !== "GET") headers.set("X-Dialo-CSRF", "1");
    if (options.body !== undefined) headers.set("Content-Type", "application/json");
    if (token) headers.set("Authorization", `Bearer ${token}`);
    let response: Response;
    try {
      response = await fetch(this.origin + "/api/v1" + path, {
        method, headers, signal: options.signal, cache: "no-store",
        credentials: cookie ? "include" : "omit",
        redirect: "error",
        body: options.body === undefined ? undefined : JSON.stringify(options.body),
      });
    } catch (error) {
      if (options.signal?.aborted) throw error;
      throw new ApiError(0);
    }
    if (!response.ok) throw new ApiError(response.status, response.headers.get("X-Request-ID") ?? undefined);
    return (response.status === 204 ? undefined : await response.json()) as T;
  }

  private async locked<T>(operation: () => Promise<T>): Promise<T> {
    if (!navigator.locks) return Promise.reject(new ApiError(503));
    return navigator.locks.request("dialo-browser-session:" + this.origin, operation);
  }

  restore() {
    if (this.rotation) return this.rotation;
    if (this.refreshBlocked) return Promise.reject(new ApiError(401));
    const epoch = this.epoch;
    this.rotation = this.locked(async () => {
      if (epoch !== this.epoch) throw new ApiError(401);
      try {
        const tokens = await this.send<Tokens>("/auth/refresh", { method: "POST", body: { client: "web" } }, true);
        if (epoch !== this.epoch) throw new ApiError(401);
        this.tokens = tokens;
      } catch (error) {
        if (epoch === this.epoch) this.clear();
        throw error;
      }
    }).finally(() => { this.rotation = null; });
    return this.rotation;
  }

  challenge(deletion = false) {
    return deletion
      ? this.request<{ nonce: string; expires_in: number }>("/auth/deletion-challenge", { method: "POST" })
      : this.send<{ nonce: string; expires_in: number }>("/auth/challenge", { method: "POST", body: { client: "web" } });
  }

  async signIn(idToken: string) {
    await this.locked(async () => {
      this.tokens = await this.send<Tokens>("/auth/google", {
        method: "POST", body: { client: "web", id_token: idToken, device_label: "Dialo website" },
      }, true);
      this.epoch++;
      this.refreshBlocked = false;
    });
    return this.request<Profile>("/me");
  }

  async request<T>(path: string, options: RequestOptions = {}, cookie = false): Promise<T> {
    if (!this.tokens) await this.restore();
    const previous = this.tokens;
    if (!previous) throw new ApiError(401);
    try {
      return await this.authorized<T>(path, options, cookie, previous);
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 401) throw error;
      if (this.tokens === previous) await this.restore();
      if (!this.tokens || this.tokens.session_id !== previous.session_id) {
        this.clear();
        throw new ApiError(401);
      }
      try {
        return await this.authorized<T>(path, options, cookie, this.tokens);
      } catch (retryError) {
        if (retryError instanceof ApiError && retryError.status === 401) this.clear();
        throw retryError;
      }
    }
  }

  private authorized<T>(path: string, options: RequestOptions, cookie: boolean, tokens: Tokens) {
    const send = () => {
      if (tokens.session_id !== this.tokens?.session_id) throw new ApiError(401);
      return this.send<T>(path, options, cookie, this.tokens.access_token);
    };
    return cookie ? this.locked(send) : send();
  }

  async logout() {
    await this.request("/auth/logout", { method: "POST" }, true);
    this.clear();
  }

  async deleteAccount(idToken: string) {
    await this.request("/me", { method: "DELETE", body: { id_token: idToken } }, true);
    this.clear();
  }

  oauthConsent(payload: {
    client_id: string;
    redirect_uri: string;
    code_challenge: string;
    code_challenge_method: "S256";
    scopes: string[];
    state?: string;
    resource?: string;
    require_call_approval: boolean;
    approved: boolean;
  }) {
    return this.request<{ redirect_to: string; code?: string | null; state?: string | null }>(
      "/oauth/authorize/consent",
      { method: "POST", body: payload }
    );
  }
}
