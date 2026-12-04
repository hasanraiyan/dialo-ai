import type { Metadata } from "next";
import { LiveUser } from "@/components/live/user";
import { dashboardMode } from "./_preview";

export const metadata: Metadata = { title: "Dashboard" };

export default async function UserDashboardPage() {
  if ((await dashboardMode()).kind === "mock" && process.env.NODE_ENV === "development") {
    const { DashboardOverview } = await import("@/components/dashboard/dashboard-overview");
    return <DashboardOverview />;
  }
  return <LiveUser section="overview" />;
}
