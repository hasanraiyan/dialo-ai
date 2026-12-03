import { notFound } from "next/navigation";

import { AdminSectionContent } from "@/components/admin/admin-sections";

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
  return <AdminSectionContent section={section} />;
}
