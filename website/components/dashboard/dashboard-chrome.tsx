"use client";

import { useId, type ReactNode } from "react";

import { DashboardShell } from "@/components/shells/dashboard-shell";
import { Label } from "@/components/ui/label";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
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
    <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 rounded-lg border border-border bg-card px-4 py-3">
      <p className="flex items-center gap-2 text-xs font-medium text-muted-foreground">
        <span aria-hidden="true" className="size-1.5 rounded-full bg-primary" />
        Mock data · Local preview only
      </p>
      <div className="flex flex-wrap items-center gap-2">
        <Label htmlFor={inputId}>Preview data</Label>
        <NativeSelect
          id={inputId}
          value={scenario}
          onChange={(event) => setScenario(event.target.value as DashboardScenario)}
        >
          {Object.entries(scenarios).map(([value, label]) => <NativeSelectOption key={value} value={value}>{label}</NativeSelectOption>)}
        </NativeSelect>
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
