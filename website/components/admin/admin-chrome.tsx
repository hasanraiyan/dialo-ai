"use client";

import { useId, type ReactNode } from "react";

import { DashboardShell } from "@/components/shells/dashboard-shell";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Label } from "@/components/ui/label";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { ADMIN_DASHBOARD_NAV_ITEMS } from "@/lib/navigation";
import type { AdminPreviewScenario, AdminRole } from "@/lib/admin-mock";

import { AdminProvider, useAdmin } from "./admin-provider";

const SCENARIOS: Record<AdminPreviewScenario, string> = {
  fixtures: "Fixtures",
  loading: "Loading",
  empty: "Empty",
  error: "Error",
};

function AdminControls() {
  const scenarioId = useId();
  const roleId = useId();
  const { scenario, setScenario, role, setRole, notice, clearNotice } = useAdmin();

  return (
    <div className="space-y-3">
      <div className="flex flex-col gap-4 rounded-lg border border-border bg-card p-4 xl:flex-row xl:items-center xl:justify-between">
        <div className="min-w-0 space-y-1.5">
          <Badge variant="secondary">Local mock</Badge>
          <p className="text-xs leading-relaxed text-muted-foreground">
            Deterministic preview data. Changes reset on reload; no backend or secret manager is contacted.
          </p>
        </div>
        <div className="grid gap-3 sm:grid-cols-[minmax(7rem,1fr)_minmax(10rem,1.35fr)] xl:shrink-0">
          <div className="min-w-0 space-y-1.5">
            <Label htmlFor={scenarioId}>Preview data</Label>
            <NativeSelect
              id={scenarioId}
              value={scenario}
              onChange={(event) => setScenario(event.target.value as AdminPreviewScenario)}
              className="w-full"
            >
              {Object.entries(SCENARIOS).map(([value, label]) => <NativeSelectOption key={value} value={value}>{label}</NativeSelectOption>)}
            </NativeSelect>
          </div>
          <div className="min-w-0 space-y-1.5">
            <Label htmlFor={roleId}>Development mock role preview</Label>
            <NativeSelect
              id={roleId}
              value={role}
              onChange={(event) => setRole(event.target.value as AdminRole)}
              className="w-full"
            >
              <NativeSelectOption value="admin">Admin (Mock)</NativeSelectOption>
              <NativeSelectOption value="super_admin">Super Admin (Mock)</NativeSelectOption>
            </NativeSelect>
          </div>
        </div>
      </div>
      {notice && (
        <div
          role={notice.kind === "error" ? "alert" : "status"}
          aria-live={notice.kind === "error" ? "assertive" : "polite"}
          className={`flex flex-wrap items-center justify-between gap-3 rounded-lg border p-3 text-sm ${notice.kind === "error" ? "border-destructive/40 bg-destructive/5 text-foreground" : "border-success/40 bg-success/5 text-foreground"}`}
        >
          <span>{notice.message}</span>
          <Button type="button" variant="outline" size="sm" onClick={clearNotice}>
            Dismiss
          </Button>
        </div>
      )}
    </div>
  );
}

export function AdminChrome({ children }: { children: ReactNode }) {
  return (
    <AdminProvider>
      <AdminFrame>{children}</AdminFrame>
    </AdminProvider>
  );
}

function AdminFrame({ children }: { children: ReactNode }) {
  const { role } = useAdmin();
  return (
    <DashboardShell
      areaLabel="Admin Console"
      roleBadge={role === "super_admin" ? "Super Admin (Mock)" : "Admin (Mock)"}
      navItems={ADMIN_DASHBOARD_NAV_ITEMS}
    >
      <AdminControls />
      {children}
    </DashboardShell>
  );
}
