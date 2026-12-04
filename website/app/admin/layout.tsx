import { LiveSession } from "@/components/live/session";
import { Suspense, type ReactNode } from "react";
import type { Metadata } from "next";

import { LoadingState } from "@/components/patterns/state-view";

import { dashboardMode } from "@/app/dashboard/_preview";

export const metadata: Metadata = {
  title: "Admin Console",
  robots: { index: false, follow: false },
};

async function GatedAdminLayout({ children }: { children: ReactNode }) {
  const mode = await dashboardMode();
  if (mode.kind === "api") return <LiveSession origin={mode.origin} googleClientId={mode.googleClientId} admin>{children}</LiveSession>;
  if (process.env.NODE_ENV === "development") {
    const { AdminChrome } = await import("@/components/admin/admin-chrome");
    return <AdminChrome>{children}</AdminChrome>;
  }
  return null;
}

export default function AdminLayout({ children }: { children: ReactNode }) {
  return (
    <Suspense fallback={<div className="mx-auto w-full max-w-6xl p-6"><LoadingState label="Loading admin console" /></div>}>
      <GatedAdminLayout>{children}</GatedAdminLayout>
    </Suspense>
  );
}
