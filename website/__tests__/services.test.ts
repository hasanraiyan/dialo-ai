import { describe, expect, it } from "vitest";

import { createMockServices } from "@/lib/services";

describe("mock services", () => {
  it("returns deterministic credits and keeps default conversation history private", async () => {
    const services = createMockServices();
    const profile = await services.account.getProfile();
    const credits = await services.account.getCreditSummary();
    const history = await services.account.listCloudHistory();

    expect(profile.ok).toBe(true);
    expect(credits.ok).toBe(true);
    expect(history.ok).toBe(true);
    if (profile.ok && credits.ok && history.ok) {
      expect(profile.data.cloudHistoryOptIn).toBe(false);
      expect(credits.data.availableCredits).toBe(840);
      expect(credits.data.reservedCredits).toBe(24);
      expect(history.data).toEqual([]);
    }
  });

  it("keeps both consents off by default and changes them independently", async () => {
    const services = createMockServices();
    expect(await services.account.getPreferences()).toEqual({
      ok: true,
      data: { cloudHistoryOptIn: false, traceContentOptIn: false },
    });
    const updated = await services.account.updateHistoryOptIn(true);
    expect(updated.ok).toBe(true);
    if (updated.ok) {
      expect(updated.data.cloudHistoryOptIn).toBe(true);
    }
    expect(await services.account.getPreferences()).toEqual({
      ok: true,
      data: { cloudHistoryOptIn: true, traceContentOptIn: false },
    });
    expect(await services.account.updateTraceConsent(true)).toEqual({
      ok: true,
      data: { cloudHistoryOptIn: true, traceContentOptIn: true },
    });
    await services.account.updateHistoryOptIn(false);
    expect(await services.account.getPreferences()).toEqual({
      ok: true,
      data: { cloudHistoryOptIn: false, traceContentOptIn: true },
    });
  });

  it("filters disabled models from public catalogue while keeping them in admin", async () => {
    const services = createMockServices();
    const publicModels = await services.catalogue.listModels();
    const adminModels = await services.admin.listAllModels();

    expect(publicModels.ok).toBe(true);
    expect(adminModels.ok).toBe(true);
    if (publicModels.ok && adminModels.ok) {
      expect(publicModels.data.some((m) => m.status === "disabled")).toBe(false);
      expect(adminModels.data.some((m) => m.status === "disabled")).toBe(true);
    }
  });

  it("supports simulated empty and error states", async () => {
    const services = createMockServices();
    const empty = await services.catalogue.listModels({ simulateEmpty: true });
    const error = await services.admin.listSystemHealth({ simulateError: true });

    expect(empty).toEqual({ ok: true, data: [] });
    expect(error.ok).toBe(false);
    expect(await services.account.listUsage({ simulateEmpty: true })).toEqual({ ok: true, data: [] });
    expect(await services.account.listTransactions({ simulateError: true })).toMatchObject({
      ok: false,
      error: { code: "UNAVAILABLE" },
    });
  });

  it("uses the same completed usage in the ledger and credit breakdown", async () => {
    const { account } = createMockServices();
    const [usage, transactions, credits] = await Promise.all([
      account.listUsage(), account.listTransactions(), account.getCreditSummary(),
    ]);
    if (!usage.ok || !transactions.ok || !credits.ok) throw new Error("Expected mock fixtures");
    expect(usage.data.reduce((total, row) => total + row.credits, 0)).toBe(credits.data.usedCredits);
    expect(credits.data.availableCredits + credits.data.reservedCredits).toBe(transactions.data[0].balance);
    expect(transactions.data.reduce((amount, row) => amount + row.credits, 0)).toBe(transactions.data[0].balance);
    expect(usage.data.every((row) => Number.isFinite(Date.parse(row.createdAt)))).toBe(true);
  });

  it("requires history consent for list, detail, and deletion and isolates mutations", async () => {
    const first = createMockServices().account;
    const second = createMockServices().account;
    const profile = await first.getProfile();
    if (!profile.ok) throw new Error("Expected a mock profile");
    expect(await first.getConversation("hist_01")).toMatchObject({ ok: false, error: { code: "NOT_FOUND" } });
    expect(await first.deleteConversation(profile.data.id, "hist_01")).toMatchObject({ ok: false });
    await first.updateHistoryOptIn(true);
    await second.updateHistoryOptIn(true);
    const history = await first.listCloudHistory();
    if (!history.ok) throw new Error("Expected opted-in fixtures");
    expect(history.data.length).toBeGreaterThan(5);
    expect(history.data[0]).not.toHaveProperty("messages");
    expect(await first.getConversation("hist_01")).toMatchObject({ ok: true, data: { messages: [{ role: "user" }, { role: "assistant" }] } });
    expect(await first.deleteConversation("another-account", "hist_01")).toMatchObject({ ok: false, error: { code: "NOT_FOUND" } });
    expect(await first.deleteConversation(profile.data.id, "hist_01")).toEqual({ ok: true, data: null });
    expect(await first.getConversation("hist_01")).toMatchObject({ ok: false });
    expect(await second.getConversation("hist_01")).toMatchObject({ ok: true });
    await second.updateHistoryOptIn(false);
    expect(await second.listCloudHistory()).toEqual({ ok: true, data: [] });
    expect(await second.getConversation("hist_01")).toMatchObject({ ok: false });
  });

  it("revokes an owned secondary session without changing fresh previews", async () => {
    const { account } = createMockServices();
    const profile = await account.getProfile();
    if (!profile.ok) throw new Error("Expected a mock profile");
    expect(await account.revokeSession("different-account", "session_demo_02")).toMatchObject({ ok: false, error: { code: "NOT_FOUND" } });
    expect(await account.revokeSession(profile.data.id, "session_demo_01")).toMatchObject({ ok: false });
    expect(await account.revokeSession(profile.data.id, "session_demo_02")).toEqual({ ok: true, data: null });
    expect(await account.listSessions()).toMatchObject({ ok: true, data: expect.arrayContaining([{ id: "session_demo_02", status: "revoked", current: false, deviceLabel: "Dialo on Pixel 8", createdAt: expect.any(String), lastActiveAt: expect.any(String) }]) });
    expect(await createMockServices().account.listSessions()).toMatchObject({
      ok: true,
      data: expect.arrayContaining([expect.objectContaining({ id: "session_demo_02", status: "active" })]),
    });
  });

  it("only rehearses account removal for the scoped mock account", async () => {
    const { account } = createMockServices();
    const profile = await account.getProfile();
    if (!profile.ok) throw new Error("Expected a mock profile");
    const before = await account.listSessions();
    expect(await account.previewAccountDeletion("different-account")).toMatchObject({ ok: false });
    expect(await account.previewAccountDeletion(profile.data.id)).toEqual({ ok: true, data: { previewOnly: true } });
    expect(await account.getProfile()).toEqual(profile);
    expect(await account.listSessions()).toEqual(before);
  });
});
