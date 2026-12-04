import { LiveAdmin } from "@/components/live/admin";
import { dashboardMode } from "@/app/dashboard/_preview";

export default async function AdminDashboardPage() {
  if ((await dashboardMode()).kind === "mock" && process.env.NODE_ENV === "development") {
    const { AdminOverview } = await import("@/components/admin/admin-overview");
    return <AdminOverview />;
  }
  return <LiveAdmin section="overview" />;
}
