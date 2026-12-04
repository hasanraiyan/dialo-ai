export type AppEnvironment = "development" | "test" | "production";
export type DataMode = "mock" | "api";

export interface WebsiteEnv {
  appEnv: AppEnvironment;
  appName: string;
  dataMode: DataMode;
  apiBaseUrl: string | null;
}

const VALID_APP_ENVS: ReadonlySet<string> = new Set([
  "development",
  "test",
  "production",
]);

const VALID_DATA_MODES: ReadonlySet<string> = new Set(["mock", "api"]);

export class EnvValidationError extends Error {
  readonly issues: ReadonlyArray<string>;

  constructor(issues: ReadonlyArray<string>) {
    super(`Invalid website environment configuration:\n- ${issues.join("\n- ")}`);
    this.name = "EnvValidationError";
    this.issues = issues;
  }
}

export function validateEnv(
  raw: Record<string, string | undefined>
): WebsiteEnv {
  const issues: string[] = [];

  const rawAppEnv =
    raw.NEXT_PUBLIC_APP_ENV ?? raw.NODE_ENV ?? "development";
  if (!VALID_APP_ENVS.has(rawAppEnv)) {
    issues.push(
      `NEXT_PUBLIC_APP_ENV must be one of development, test, production (received "${rawAppEnv}")`
    );
  }

  const rawAppName = raw.NEXT_PUBLIC_APP_NAME?.trim() || "Dialo Cloud";
  if (rawAppName.length === 0) {
    issues.push("NEXT_PUBLIC_APP_NAME must not be empty");
  }

  const rawDataMode = raw.NEXT_PUBLIC_DATA_MODE ?? "mock";
  if (!VALID_DATA_MODES.has(rawDataMode)) {
    issues.push(
      `NEXT_PUBLIC_DATA_MODE must be "mock" or "api" (received "${rawDataMode}")`
    );
  }

  const rawApiBaseUrl = raw.NEXT_PUBLIC_API_BASE_URL?.trim() || null;
  if (rawDataMode === "api" && !rawApiBaseUrl) {
    issues.push(
      "NEXT_PUBLIC_API_BASE_URL is required when NEXT_PUBLIC_DATA_MODE is \"api\""
    );
  }

  if (rawApiBaseUrl) {
    try {
      const parsed = new URL(rawApiBaseUrl);
      if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
        issues.push(
          "NEXT_PUBLIC_API_BASE_URL must use http:// or https:// protocol"
        );
      }
    } catch {
      issues.push(
        `NEXT_PUBLIC_API_BASE_URL must be a valid URL (received "${rawApiBaseUrl}")`
      );
    }
  }

  if (issues.length > 0) {
    throw new EnvValidationError(issues);
  }

  return {
    appEnv: rawAppEnv as AppEnvironment,
    appName: rawAppName,
    dataMode: rawDataMode as DataMode,
    apiBaseUrl: rawApiBaseUrl,
  };
}

let cachedEnv: WebsiteEnv | null = null;

export function getWebsiteEnv(): WebsiteEnv {
  if (!cachedEnv) {
    cachedEnv = validateEnv({
      NODE_ENV: process.env.NODE_ENV,
      NEXT_PUBLIC_APP_ENV: process.env.NEXT_PUBLIC_APP_ENV,
      NEXT_PUBLIC_APP_NAME: process.env.NEXT_PUBLIC_APP_NAME,
      NEXT_PUBLIC_DATA_MODE: process.env.NEXT_PUBLIC_DATA_MODE,
      NEXT_PUBLIC_API_BASE_URL: process.env.NEXT_PUBLIC_API_BASE_URL,
    });
  }
  return cachedEnv;
}

export function resetEnvCacheForTesting(): void {
  cachedEnv = null;
}

export function isDashboardPreviewEnabled(
  raw: Record<string, string | undefined>
): boolean {
  if (
    raw.DIALO_ENABLE_DASHBOARD_PREVIEW !== "true" ||
    (raw.NEXT_PUBLIC_DATA_MODE ?? "mock") !== "mock" ||
    raw.NEXT_PUBLIC_APP_ENV === "production"
  ) {
    return false;
  }

  return raw.NODE_ENV === "development";
}

export function liveConfiguration(raw: Record<string, string | undefined>) {
  const origin = raw.NEXT_PUBLIC_API_BASE_URL ?? "";
  const googleClientId = raw.NEXT_PUBLIC_GOOGLE_CLIENT_ID ?? "";
  let url: URL | undefined;
  try { url = new URL(origin); } catch { /* Report the configuration error below. */ }
  if (!url || url.protocol !== "https:" || url.origin !== origin || !/^[a-zA-Z0-9-]+\.apps\.googleusercontent\.com$/.test(googleClientId)) {
    throw new EnvValidationError(["Set an exact HTTPS NEXT_PUBLIC_API_BASE_URL origin and a Google web NEXT_PUBLIC_GOOGLE_CLIENT_ID."]);
  }
  return { origin, googleClientId };
}
