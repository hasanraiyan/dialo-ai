import { LiveConversation } from "@/components/live/user";
import { dashboardMode } from "../../_preview";

export default async function DashboardConversationPage({ params }: PageProps<"/dashboard/conversations/[id]">) {
  const { id } = await params;
  if ((await dashboardMode()).kind === "mock" && process.env.NODE_ENV === "development") {
    const { ConversationView } = await import("@/components/dashboard/history-views");
    return <ConversationView id={id} />;
  }
  return <LiveConversation id={id} />;
}
