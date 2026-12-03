import { describe, expect, it } from "vitest";

import { createMockAdminService } from "@/lib/admin-mock";

describe("isolated mock admin service", () => {
  it("returns deterministic overview and independent user/provider stores", async () => {
    const first = createMockAdminService();
    const second = createMockAdminService();
    const before = await first.getOverview();
    expect(before).toMatchObject({
      ok: true,
      data: {
        userCount: 10,
        activeUsers: 8,
        suspendedUsers: 2,
        enabledProviders: 3,
      },
    });

    await first.setUserStatus("usr_demo_01", "suspended", "admin");
    await first.setProviderEnabled("google", false, "admin");
    const firstUsers = await first.listUsers();
    const secondUsers = await second.listUsers();
    const secondProviders = await second.listProviders();

    expect(firstUsers).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({ id: "usr_demo_01", status: "suspended" })]) });
    expect(secondUsers).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({ id: "usr_demo_01", status: "active" })]) });
    expect(secondProviders).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({ id: "google", enabled: true })]) });
  });

  it("rejects credit changes with an invalid amount or reason without mutating balance, ledger or audit", async () => {
    const service = createMockAdminService();
    const initialUsers = await service.listUsers();
    const initialAudit = await service.listAudit();
    const invalidAmount = await service.adjustCredits("usr_demo_01", 0, "grant", "Valid reason for support", "admin");
    const blankReason = await service.adjustCredits("usr_demo_01", 20, "grant", "   ", "admin");
    const vagueReason = await service.adjustCredits("usr_demo_01", 20, "grant", "test", "admin");

    expect(invalidAmount).toMatchObject({ ok: false, error: { code: "VALIDATION_ERROR" } });
    expect(blankReason).toMatchObject({ ok: false, error: { code: "VALIDATION_ERROR" } });
    expect(vagueReason).toMatchObject({ ok: false, error: { code: "VALIDATION_ERROR" } });
    expect(await service.listUsers()).toEqual(initialUsers);
    expect(await service.listCreditAdjustments()).toEqual({ ok: true, data: [] });
    expect(await service.listAudit()).toEqual(initialAudit);
  });

  it("records a confirmed-style credit adjustment in balance, reconciliation and audit with actor and reason", async () => {
    const service = createMockAdminService();
    const result = await service.adjustCredits("usr_demo_01", 25, "grant", "Courtesy grant after verified beta support request", "super_admin");

    expect(result).toMatchObject({
      ok: true,
      data: {
        accountName: "Amina Rahman",
        amount: 25,
        balanceAfter: 865,
        reason: "Courtesy grant after verified beta support request",
        actor: "Super Admin (Mock)",
        createdAt: "2026-12-03T12:00:00.000Z",
      },
    });
    expect(await service.listUsers()).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({ id: "usr_demo_01", credits: 865 })]) });
    expect(await service.listCreditAdjustments()).toMatchObject({ ok: true, data: [expect.objectContaining({ amount: 25, balanceAfter: 865 })] });
    expect(await service.listAudit()).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({
      actor: "Super Admin (Mock)",
      action: "credit.adjustment.granted",
      target: "Amina Rahman",
      reason: "Courtesy grant after verified beta support request",
    })]) });
  });

  it("validates catalogue changes, links models to providers and audits status transitions", async () => {
    const service = createMockAdminService();
    const invalid = await service.saveModel({
      id: "bad ID",
      name: "New Model",
      providerId: "google",
      capabilities: ["chat"],
      status: "active",
      creditsPerRequest: 2,
    }, "admin");
    expect(invalid).toMatchObject({ ok: false, error: { code: "VALIDATION_ERROR" } });

    const saved = await service.saveModel({
      id: "google-new-model",
      name: "Google New Model",
      providerId: "google",
      capabilities: ["chat", "image"],
      status: "active",
      creditsPerRequest: 2.5,
    }, "admin");
    expect(saved).toMatchObject({ ok: true, data: { id: "google-new-model", status: "active" } });
    expect(await service.listProviders()).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({ id: "google", modelIds: expect.arrayContaining(["google-new-model"]) })]) });
    expect(await service.setModelStatus("google-new-model", "disabled", "admin")).toMatchObject({ ok: true, data: { status: "disabled" } });
    expect(await service.listAudit()).toMatchObject({ ok: true, data: expect.arrayContaining([
      expect.objectContaining({ action: "model.created", target: "Google New Model" }),
      expect.objectContaining({ action: "model.status.changed", target: "Google New Model" }),
    ]) });
  });

  it("validates versioned prices and archives the prior current version atomically", async () => {
    const service = createMockAdminService();
    const invalid = await service.savePrice({
      id: "",
      modelId: "gemini-2.5-flash",
      version: "latest",
      capability: "chat",
      credits: -1,
      unit: "1K tokens",
      status: "current",
      effectiveAt: "2026-12-10T00:00:00.000Z",
    }, "admin");
    expect(invalid).toMatchObject({ ok: false, error: { code: "VALIDATION_ERROR" } });

    const result = await service.savePrice({
      id: "",
      modelId: "gemini-2.5-flash",
      version: "v2.0",
      capability: "chat",
      credits: 2.25,
      unit: "1K tokens",
      status: "current",
      effectiveAt: "2026-12-10T00:00:00.000Z",
    }, "admin");
    expect(result).toMatchObject({ ok: true, data: { version: "v2.0", status: "current" } });
    expect(await service.listPrices()).toMatchObject({ ok: true, data: expect.arrayContaining([
      expect.objectContaining({ modelId: "gemini-2.5-flash", version: "v1.0", status: "archived" }),
      expect.objectContaining({ modelId: "gemini-2.5-flash", version: "v2.0", status: "current" }),
    ]) });
  });

  it("enforces Super Admin-only flags, validates settings and audits successful changes", async () => {
    const service = createMockAdminService();
    const before = await service.listFeatureFlags();
    expect(await service.setFeatureFlag("providerFailover", true, "admin")).toMatchObject({ ok: false, error: { code: "FORBIDDEN" } });
    expect(await service.listFeatureFlags()).toEqual(before);
    expect(await service.saveSettings({ defaultModelId: "unknown", maxRequestsPerMinute: 60, traceRetentionDays: 14 }, "admin")).toMatchObject({ ok: false, error: { code: "VALIDATION_ERROR" } });
    expect(await service.setFeatureFlag("providerFailover", true, "super_admin")).toMatchObject({ ok: true, data: { enabled: true } });
    expect(await service.listAudit()).toMatchObject({ ok: true, data: expect.arrayContaining([expect.objectContaining({
      actor: "Super Admin (Mock)",
      action: "feature_flag.updated",
      target: "providerFailover",
    })]) });
  });

  it("exposes simulated empty/error states and safe provider secret-reference metadata", async () => {
    const service = createMockAdminService();
    expect(await service.listUsers({ simulateEmpty: true })).toEqual({ ok: true, data: [] });
    expect(await service.listTraces({ simulateError: true })).toMatchObject({ ok: false, error: { code: "UNAVAILABLE" } });
    const providers = await service.listProviders();
    expect(providers).toMatchObject({ ok: true, data: expect.arrayContaining([
      expect.objectContaining({ id: "openai", secretReference: "provider.openai.api-key" }),
    ]) });
    if (providers.ok) {
      expect(JSON.stringify(providers.data)).not.toMatch(/sk-[A-Za-z0-9]{8,}/);
      expect(providers.data.every((provider) => !("secret" in provider) && !("credential" in provider))).toBe(true);
    }
  });
});
