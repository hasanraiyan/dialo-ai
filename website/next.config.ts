import type { NextConfig } from "next";
import { createMDX } from "fumadocs-mdx/next";

import { PHASE_PRODUCTION_BUILD } from "next/constants";
import { liveConfiguration } from "./lib/env";

const withMDX = createMDX();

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
  async rewrites() {
    return [
      {
        source: "/docs/llms.txt",
        destination: "/llms.txt",
      },
      {
        source: "/docs/llms-full.txt",
        destination: "/llms-full.txt",
      },
    ];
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
  if (
    phase === PHASE_PRODUCTION_BUILD &&
    !process.argv.includes("typegen") &&
    process.env.VERCEL_ENV !== "preview"
  ) {
    if (process.env.NEXT_PUBLIC_DATA_MODE !== "api") {
      throw new Error("Production requires NEXT_PUBLIC_DATA_MODE=api.");
    }
    liveConfiguration(process.env);
  }
  return withMDX(nextConfig);
}
