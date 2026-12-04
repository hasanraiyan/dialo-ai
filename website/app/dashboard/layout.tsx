import { LiveSession } from "@/components/live/session";
import { Suspense, type ReactNode } from "react";
import type { Metadata } from "next";

import { LoadingState } from "@/components/patterns/state-view";

import { dashboardMode } from "./_preview";

export const metadata: Metadata = { robots: { index: false, follow: false } };

async function GatedDashboardLayout({ children }: { children: ReactNode }) {
  const mode = await dashboardMode();
  if (mode.kind === "api") return <LiveSession origin={mode.origin} googleClientId={mode.googleClientId}>{children}</LiveSession>;
  if (process.env.NODE_ENV === "development") {
    const { DashboardChrome } = await import("@/components/dashboard/dashboard-chrome");
    return <DashboardChrome>{children}</DashboardChrome>;
  }
  return null;
}

export default function DashboardLayout({ children }: { children: ReactNode }) {
  return (
    <Suspense fallback={
      <div className="mx-auto w-full max-w-6xl p-6">
        <LoadingState label="Loading dashboard" />
      </div>
    }>
      <GatedDashboardLayout>{children}</GatedDashboardLayout>
    </Suspense>
  );
}
