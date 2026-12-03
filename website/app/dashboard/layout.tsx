import { Suspense, type ReactNode } from "react";
import type { Metadata } from "next";

import { DashboardChrome } from "@/components/dashboard/dashboard-chrome";
import { LoadingState } from "@/components/patterns/state-view";

import { requireDashboardPreview } from "./_preview";

export const metadata: Metadata = { robots: { index: false, follow: false } };

async function PreviewLayout({ children }: { children: ReactNode }) {
  await requireDashboardPreview();
  return <DashboardChrome>{children}</DashboardChrome>;
}

export default function DashboardLayout({ children }: { children: ReactNode }) {
  return (
    <Suspense fallback={
      <div className="mx-auto w-full max-w-6xl p-6">
        <LoadingState label="Loading dashboard preview" />
      </div>
    }>
      <PreviewLayout>{children}</PreviewLayout>
    </Suspense>
  );
}
