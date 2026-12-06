import { Developers } from "@/components/live/developers";
import { dashboardMode } from "../_preview";

export default async function DevelopersPage() {
  const mode = await dashboardMode();
  if (mode.kind === "mock") {
    return <div className="space-y-2"><h1 className="text-2xl font-semibold">Developer console</h1>
      <p className="text-muted-foreground">Connect the dashboard to Dialo Cloud to manage developer projects.</p>
    </div>;
  }
  return <Developers />;
}
