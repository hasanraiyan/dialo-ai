import { describe, expect, it } from "vitest";

import { EnvValidationError, validateEnv } from "@/lib/env";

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
