import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiError, LiveApi, credits } from "@/lib/live-api";

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status });
const session = (token: string, id = "session") => ({ access_token: token, session_id: id });

function configure() {
  const fetch = vi.fn<typeof globalThis.fetch>();
  vi.stubGlobal("fetch", fetch);
  vi.stubGlobal("navigator", { locks: { request: async (_: string, task: () => unknown) => task() } });
  const expired = vi.fn();
  return { fetch, expired, api: new LiveApi("https://api.example.test", expired) };
}

afterEach(() => vi.unstubAllGlobals());

describe("live API", () => {
  it("uses credentialed CSRF-protected rotation and explicit bearer transport", async () => {
    const { api, fetch } = configure();
    fetch.mockResolvedValueOnce(json(session("first"))).mockResolvedValueOnce(json({ id: "owner" }));
    await expect(api.request("/me")).resolves.toEqual({ id: "owner" });
    const [, rotation] = fetch.mock.calls[0];
    expect(rotation).toMatchObject({ credentials: "include", method: "POST", body: '{"client":"web"}', redirect: "error" });
    expect((rotation!.headers as Headers).get("X-Dialo-CSRF")).toBe("1");
    const [, profile] = fetch.mock.calls[1];
    expect(profile?.credentials).toBe("omit");
    expect((profile!.headers as Headers).get("Authorization")).toBe("Bearer first");
  });

  it("coalesces concurrent refresh and retries each rejected request once", async () => {
    const { api, fetch } = configure();
    fetch.mockImplementation(async (url, options) => {
      if (String(url).endsWith("/auth/refresh")) return json(session(fetch.mock.calls.length === 1 ? "first" : "second"));
      return (options!.headers as Headers).get("Authorization") === "Bearer first" ? json({}, 401) : json({ ok: true });
    });
    await api.restore();
    await expect(Promise.all([api.request("/wallet"), api.request("/preferences")])).resolves.toEqual([{ ok: true }, { ok: true }]);
    expect(fetch.mock.calls.filter(([url]) => String(url).endsWith("/auth/refresh"))).toHaveLength(2);
  });

  it("requires sign-in again after an ambiguous rotation failure", async () => {
    const { api, fetch, expired } = configure();
    fetch.mockRejectedValueOnce(new Error("network"));
    await expect(api.restore()).rejects.toMatchObject({ status: 0 });
    await expect(api.restore()).rejects.toBeInstanceOf(ApiError);
    expect(expired).toHaveBeenCalledOnce();
    expect(fetch).toHaveBeenCalledOnce();
  });

  it("never retries a mutation using a different browser session", async () => {
    const { api, fetch, expired } = configure();
    fetch.mockResolvedValueOnce(json(session("first"))).mockResolvedValueOnce(json({}, 401))
      .mockResolvedValueOnce(json(session("second", "another")));
    await expect(api.request("/preferences", { method: "PATCH", body: { history_enabled: true } })).rejects.toMatchObject({ status: 401 });
    expect(expired).toHaveBeenCalledOnce();
    expect(fetch.mock.calls.filter(([url]) => String(url).endsWith("/preferences"))).toHaveLength(1);
  });

  it("keeps microcredits exact past JavaScript's safe integer range", () => {
    expect(credits("9000000000000000001")).toMatch(/\.000001$/);
    expect(credits("-1200000")).toBe("-1.2");
  });
});
