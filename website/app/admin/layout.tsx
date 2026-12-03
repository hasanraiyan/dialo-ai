import { Suspense, type ReactNode } from "react";
import type { Metadata } from "next";

import { AdminChrome } from "@/components/admin/admin-chrome";
import { LoadingState } from "@/components/patterns/state-view";

import { requireDashboardPreview } from "@/app/dashboard/_preview";

export const metadata: Metadata = {
  title: "Admin Console",
  robots: { index: false, follow: false },
};

async function GatedAdminLayout({ children }: { children: ReactNode }) {
  await requireDashboardPreview();
  return <AdminChrome>{children}</AdminChrome>;
}

export default function AdminLayout({ children }: { children: ReactNode }) {
  return (
    <Suspense fallback={<div className="mx-auto w-full max-w-6xl p-6"><LoadingState label="Loading admin preview" /></div>}>
      <GatedAdminLayout>{children}</GatedAdminLayout>
    </Suspense>
  );
}
