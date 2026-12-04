import { LoadingState } from "@/components/patterns/state-view";

export default function DashboardLoading() {
  return <LoadingState label="Loading dashboard" rows={4} />;
}
