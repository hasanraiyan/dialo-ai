import { notFound } from "next/navigation";

import { LiveAdmin } from "@/components/live/admin";
import { dashboardMode } from "@/app/dashboard/_preview";

const ADMIN_SECTIONS = new Set([
  "users",
  "providers",
  "models",
  "pricing",
  "credits",
  "usage",
  "traces",
  "settings",
  "audit",
]);

export default async function AdminSectionPage({ params }: PageProps<"/admin/[section]">) {
  const { section } = await params;
  if (!ADMIN_SECTIONS.has(section)) notFound();
  if ((await dashboardMode()).kind === "mock" && process.env.NODE_ENV === "development") {
    const { AdminSectionContent } = await import("@/components/admin/admin-sections");
    return <AdminSectionContent section={section} />;
  }
  return <LiveAdmin section={section} />;
}
