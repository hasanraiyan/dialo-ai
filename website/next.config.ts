import type { NextConfig } from "next";

import { PHASE_PRODUCTION_BUILD } from "next/constants";
import { liveConfiguration } from "./lib/env";

const nextConfig: NextConfig = {
  /* config options here */
  experimental: {
    agentFeedback: true,
  },
  cacheComponents: true,
  partialPrefetching: true,
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
  async headers() {
    return [
      {
        source: "/(.*)",
        headers: [
          {
            key: "Cross-Origin-Opener-Policy",
            value: "same-origin-allow-popups",
          },
        ],
      },
    ];
  },
};

export default function configure(phase: string) {
  if (phase === PHASE_PRODUCTION_BUILD && !process.argv.includes("typegen")) {
    if (process.env.NEXT_PUBLIC_DATA_MODE !== "api") throw new Error("Production requires NEXT_PUBLIC_DATA_MODE=api.");
    liveConfiguration(process.env);
  }
  return nextConfig;
}
