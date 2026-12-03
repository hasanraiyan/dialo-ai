import { LoadingState } from "@/components/patterns/state-view";

export default function AdminLoading() {
  return <div className="mx-auto w-full max-w-6xl p-6"><LoadingState label="Loading admin preview" /></div>;
}
