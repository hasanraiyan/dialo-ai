import { notFound } from "next/navigation";
import { LiveUser } from "@/components/live/user";
import { dashboardMode } from "../_preview";

const sections = new Set(["credits", "models", "usage", "transactions", "conversations",
  "sessions", "profile", "preferences", "account", "traces", "sign-in"]);

export default async function DashboardSectionPage({ params }: PageProps<"/dashboard/[section]">) {
  const { section } = await params;
  if (!sections.has(section)) notFound();
  if ((await dashboardMode()).kind === "mock" && process.env.NODE_ENV === "development") {
    const { PreviewSection } = await import("@/components/dashboard/preview-section");
    return <PreviewSection section={section} />;
  }
  return <LiveUser section={section} />;
}
