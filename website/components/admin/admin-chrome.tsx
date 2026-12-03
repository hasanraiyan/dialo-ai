"use client";

import { useId, type ReactNode } from "react";

import { DashboardShell } from "@/components/shells/dashboard-shell";
import { Badge } from "@/components/ui/badge";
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
      <div className="flex flex-col gap-3 border border-border bg-muted/20 p-3 sm:flex-row sm:items-center sm:justify-between">
        <div className="flex min-w-0 items-center gap-2">
          <Badge variant="outline">Local mock</Badge>
          <p className="text-xs leading-relaxed text-muted-foreground">
            Deterministic preview data. Changes reset on reload; no backend or secret manager is contacted.
          </p>
        </div>
        <div className="flex flex-wrap items-end gap-3">
          <div className="space-y-1">
            <label htmlFor={scenarioId} className="block text-xs font-medium text-muted-foreground">Preview data</label>
            <select
              id={scenarioId}
              value={scenario}
              onChange={(event) => setScenario(event.target.value as AdminPreviewScenario)}
              className="h-8 min-w-24 border border-input bg-background px-2 text-xs text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            >
              {Object.entries(SCENARIOS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select>
          </div>
          <div className="space-y-1">
            <label htmlFor={roleId} className="block text-xs font-medium text-muted-foreground">Development mock role preview</label>
            <select
              id={roleId}
              value={role}
              onChange={(event) => setRole(event.target.value as AdminRole)}
              className="h-8 min-w-36 border border-input bg-background px-2 text-xs text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            >
              <option value="admin">Admin (Mock)</option>
              <option value="super_admin">Super Admin (Mock)</option>
            </select>
          </div>
        </div>
      </div>
      {notice && (
        <div
          role={notice.kind === "error" ? "alert" : "status"}
          aria-live={notice.kind === "error" ? "assertive" : "polite"}
          className={`flex items-start justify-between gap-3 border p-3 text-sm ${notice.kind === "error" ? "border-destructive/40 bg-destructive/5 text-destructive" : "border-success/40 bg-success/5 text-foreground"}`}
        >
          <span>{notice.message}</span>
          <button type="button" onClick={clearNotice} className="shrink-0 rounded-sm px-1 text-xs underline underline-offset-2 focus-visible:outline-2 focus-visible:outline-ring">
            Dismiss
          </button>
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
