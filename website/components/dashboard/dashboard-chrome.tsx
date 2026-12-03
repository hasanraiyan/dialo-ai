"use client";

import { useId, type ReactNode } from "react";

import { DashboardShell } from "@/components/shells/dashboard-shell";
import { USER_DASHBOARD_NAV_ITEMS } from "@/lib/navigation";
import type { WebsiteServices } from "@/lib/services";

import { DashboardProvider, useDashboard, type DashboardScenario } from "./dashboard-provider";

const scenarios: Record<DashboardScenario, string> = {
  fixtures: "Fixtures",
  loading: "Loading",
  empty: "Empty",
  error: "Error",
};

function PreviewControl() {
  const inputId = useId();
  const { scenario, setScenario } = useDashboard();

  return (
    <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 rounded-lg border border-border bg-muted/30 px-3 py-2">
      <p className="flex items-center gap-2 text-xs font-medium text-muted-foreground">
        <span aria-hidden="true" className="size-1.5 rounded-full bg-blue-600 dark:bg-blue-400" />
        Mock data · Local preview only
      </p>
      <div className="flex items-center gap-2">
        <label htmlFor={inputId} className="text-xs font-medium text-muted-foreground">Preview data</label>
        <select
          id={inputId}
          value={scenario}
          onChange={(event) => setScenario(event.target.value as DashboardScenario)}
          className="min-h-8 rounded-md border border-input bg-background px-2 text-xs text-foreground"
        >
          {Object.entries(scenarios).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </div>
    </div>
  );
}

export function DashboardChrome({ children, services }: { children: ReactNode; services?: WebsiteServices }) {
  return (
    <DashboardProvider services={services}>
      <DashboardShell areaLabel="Dialo Dashboard" roleBadge="User (Mock)" navItems={USER_DASHBOARD_NAV_ITEMS}>
        <PreviewControl />
        {children}
      </DashboardShell>
    </DashboardProvider>
  );
}
