import { notFound } from "next/navigation";
import { connection } from "next/server";
import { isDashboardPreviewEnabled, liveConfiguration } from "@/lib/env";

export async function dashboardMode() {
  await connection();
  if (isDashboardPreviewEnabled(process.env)) {
    return { kind: "mock" } as const;
  }
  if (process.env.NEXT_PUBLIC_DATA_MODE !== "api") notFound();
  return { kind: "api", ...liveConfiguration(process.env) } as const;
}
