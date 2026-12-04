import { resolve } from "node:path";
import { defineConfig } from "@playwright/test";

export default defineConfig({
  testDir: "./e2e",
  workers: 1,
  use: {
    baseURL: "https://app.dialo.localhost:3443",
    ignoreHTTPSErrors: true,
    launchOptions: {
      executablePath: process.env.DIALO_E2E_CHROMIUM || undefined,
      args: ["--host-resolver-rules=MAP *.dialo.localhost 127.0.0.1"],
    },
  },
  webServer: [
    { command: "node e2e/https-next.mjs", url: "https://127.0.0.1:3443/", ignoreHTTPSErrors: true },
    {
      command: `"${process.env.DIALO_E2E_PYTHON ?? "python"}" -m tests.website_server`,
      cwd: resolve("../backend"),
      url: "https://127.0.0.1:3444/readyz", ignoreHTTPSErrors: true,
    },
  ],
});
