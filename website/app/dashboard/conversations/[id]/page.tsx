import { ConversationView } from "@/components/dashboard/history-views";

import { requireDashboardPreview } from "../../_preview";

export default async function DashboardConversationPage({ params }: { params: Promise<{ id: string }> }) {
  await requireDashboardPreview();
  const { id } = await params;
  return <ConversationView id={id} />;
}
