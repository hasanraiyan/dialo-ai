import type { ReactNode } from "react";

import { EmptyState, ErrorState, LoadingState } from "@/components/patterns/state-view";

import type { DashboardQuery } from "./dashboard-provider";

const creditFormat = new Intl.NumberFormat("en-US", { maximumFractionDigits: 3 });
const timestampFormat = new Intl.DateTimeFormat("en-US", {
  year: "numeric",
  month: "short",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
  timeZone: "UTC",
  timeZoneName: "short",
});

export function formatCredits(value: number) {
  return creditFormat.format(value);
}

export function formatTimestamp(value: string) {
  return timestampFormat.format(new Date(value));
}

export function DashboardHeading({ title, description, actions }: {
  title: string;
  description?: string;
  actions?: ReactNode;
}) {
  return (
    <header className="flex flex-col justify-between gap-3 sm:flex-row sm:items-end">
      <div className="min-w-0 space-y-1.5">
        <h1 className="text-2xl font-semibold tracking-tight sm:text-3xl">{title}</h1>
        {description && <p className="max-w-2xl text-sm leading-relaxed text-muted-foreground">{description}</p>}
      </div>
      {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
    </header>
  );
}

export function DashboardState<T>({ query, label, children, emptyTitle, emptyDescription }: {
  query: DashboardQuery<T>;
  label: string;
  children: (data: T) => ReactNode;
  emptyTitle?: string;
  emptyDescription?: string;
}) {
  if (query.status === "loading") return <LoadingState label={`Loading ${label}`} rows={4} />;
  if (query.status === "error") return <ErrorState message={query.message} onRetry={query.retry} />;
  if (Array.isArray(query.data) && query.data.length === 0 && emptyTitle && emptyDescription) {
    return <EmptyState title={emptyTitle} description={emptyDescription} />;
  }
  return children(query.data);
}
