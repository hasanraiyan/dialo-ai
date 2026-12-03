import { describe, expect, it } from "vitest";

import { EnvValidationError, isDashboardPreviewEnabled, validateEnv } from "@/lib/env";

describe("validateEnv", () => {
  it("accepts default mock configuration without API URL", () => {
    const env = validateEnv({});
    expect(env).toEqual({
      appEnv: "development",
      appName: "Dialo Cloud",
      dataMode: "mock",
      apiBaseUrl: null,
    });
  });

  it("accepts valid api mode with https URL", () => {
    const env = validateEnv({
      NEXT_PUBLIC_APP_ENV: "production",
      NEXT_PUBLIC_APP_NAME: "Dialo Cloud",
      NEXT_PUBLIC_DATA_MODE: "api",
      NEXT_PUBLIC_API_BASE_URL: "https://api.dialo.example",
    });
    expect(env.dataMode).toBe("api");
    expect(env.apiBaseUrl).toBe("https://api.dialo.example");
  });

  it("rejects api mode without NEXT_PUBLIC_API_BASE_URL", () => {
    expect(() =>
      validateEnv({
        NEXT_PUBLIC_DATA_MODE: "api",
      })
    ).toThrowError(EnvValidationError);
  });

  it("rejects invalid NEXT_PUBLIC_DATA_MODE or invalid URL", () => {
    expect(() =>
      validateEnv({
        NEXT_PUBLIC_DATA_MODE: "live",
        NEXT_PUBLIC_API_BASE_URL: "not-a-url",
      })
    ).toThrowError(EnvValidationError);
  });
});

describe("isDashboardPreviewEnabled", () => {
  const optedIn = { DIALO_ENABLE_DASHBOARD_PREVIEW: "true" };

  it("requires an explicit local development opt-in", () => {
    expect(isDashboardPreviewEnabled({ NODE_ENV: "development" })).toBe(false);
    expect(isDashboardPreviewEnabled({ ...optedIn, NODE_ENV: "development" })).toBe(true);
    expect(isDashboardPreviewEnabled({ ...optedIn, NODE_ENV: "test" })).toBe(false);
  });

  it("permits opted-in Vercel Preview and blocks deployed production", () => {
    const deployed = { ...optedIn, NODE_ENV: "production", VERCEL: "1" };
    expect(isDashboardPreviewEnabled({ ...deployed, VERCEL_ENV: "preview" })).toBe(true);
    for (const VERCEL_ENV of ["production", "development", undefined]) {
      expect(isDashboardPreviewEnabled({ ...deployed, VERCEL_ENV })).toBe(false);
    }
  });

  it("fails closed for an API data mode or presentation-only environment", () => {
    expect(isDashboardPreviewEnabled({
      ...optedIn,
      NODE_ENV: "development",
      NEXT_PUBLIC_DATA_MODE: "api",
    })).toBe(false);
    expect(isDashboardPreviewEnabled({
      ...optedIn,
      NODE_ENV: "production",
      NEXT_PUBLIC_APP_ENV: "development",
      VERCEL_ENV: "preview",
    })).toBe(false);
    expect(isDashboardPreviewEnabled({
      ...optedIn,
      NODE_ENV: "development",
      NEXT_PUBLIC_APP_ENV: "production",
    })).toBe(false);
  });
});
