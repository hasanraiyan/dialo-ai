import type { Metadata } from "next";

import { DashboardOverview } from "@/components/dashboard/dashboard-overview";

import { requireDashboardPreview } from "./_preview";

export const metadata: Metadata = { title: "Dashboard" };

export default async function UserDashboardPage() {
  await requireDashboardPreview();
  return <DashboardOverview />;
}
