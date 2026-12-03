import { describe, expect, it } from "vitest";

import { createMockServices } from "@/lib/services";

describe("mock services", () => {
  it("returns deterministic account, credit, and history fixtures", async () => {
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
      expect(history.data.length).toBeGreaterThan(0);
    }
  });

  it("supports toggling mock cloud history opt-in", async () => {
    const services = createMockServices();
    const updated = await services.account.updateHistoryOptIn(true);
    expect(updated.ok).toBe(true);
    if (updated.ok) {
      expect(updated.data.cloudHistoryOptIn).toBe(true);
    }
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
  });
});
