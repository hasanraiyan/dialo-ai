"use client";

import * as React from "react";

import { DataTable, type DataTableColumn } from "@/components/patterns/data-table";
import { DisabledState, ErrorState, LoadingState } from "@/components/patterns/state-view";
import { DashboardShell } from "@/components/shells/dashboard-shell";
import { Badge } from "@/components/ui/badge";
import { ADMIN_DASHBOARD_NAV_ITEMS } from "@/lib/navigation";
import {
  services,
  type ModelCatalogueItem,
  type SystemHealthItem,
} from "@/lib/services";

const HEALTH_COLUMNS: ReadonlyArray<DataTableColumn<SystemHealthItem>> = [
  {
    id: "component",
    header: "Component",
    cell: (row) => <span className="font-medium">{row.component}</span>,
  },
  {
    id: "status",
    header: "Status",
    cell: (row) => (
      <Badge
        variant={
          row.status === "healthy"
            ? "secondary"
            : row.status === "degraded"
              ? "outline"
              : "destructive"
        }
      >
        {row.status}
      </Badge>
    ),
  },
  {
    id: "latency",
    header: "Latency",
    align: "right",
    cell: (row) => (row.latencyMs > 0 ? `${row.latencyMs} ms` : "—"),
  },
  {
    id: "notes",
    header: "Notes",
    cell: (row) => (
      <span className="text-muted-foreground">{row.notes}</span>
    ),
  },
];

const ADMIN_MODEL_COLUMNS: ReadonlyArray<DataTableColumn<ModelCatalogueItem>> = [
  {
    id: "name",
    header: "Model",
    cell: (row) => <span className="font-medium">{row.name}</span>,
  },
  {
    id: "provider",
    header: "Provider",
    cell: (row) => row.provider,
  },
  {
    id: "status",
    header: "State",
    cell: (row) => <Badge variant="outline">{row.status}</Badge>,
  },
  {
    id: "credits",
    header: "Credits / Req",
    align: "right",
    cell: (row) => row.creditsPerRequest,
  },
];

export default function AdminDashboardPage() {
  const [health, setHealth] = React.useState<ReadonlyArray<SystemHealthItem>>(
    []
  );
  const [models, setModels] = React.useState<ReadonlyArray<ModelCatalogueItem>>(
    []
  );
  const [status, setStatus] = React.useState<"loading" | "ready" | "error">(
    "loading"
  );

  const loadAdmin = React.useCallback(async () => {
    setStatus("loading");
    const [healthRes, modelsRes] = await Promise.all([
      services.admin.listSystemHealth(),
      services.admin.listAllModels(),
    ]);

    if (!healthRes.ok || !modelsRes.ok) {
      setStatus("error");
      return;
    }

    setHealth(healthRes.data);
    setModels(modelsRes.data);
    setStatus("ready");
  }, []);

  React.useEffect(() => {
    let active = true;
    void Promise.all([
      services.admin.listSystemHealth(),
      services.admin.listAllModels(),
    ]).then(([healthRes, modelsRes]) => {
      if (!active) return;
      if (!healthRes.ok || !modelsRes.ok) {
        setStatus("error");
        return;
      }
      setHealth(healthRes.data);
      setModels(modelsRes.data);
      setStatus("ready");
    });
    return () => {
      active = false;
    };
  }, []);

  return (
    <DashboardShell
      areaLabel="Admin Console"
      roleBadge="Admin (Mock)"
      navItems={ADMIN_DASHBOARD_NAV_ITEMS}
    >
      {status === "loading" ? (
        <LoadingState label="Loading admin console" rows={4} />
      ) : status === "error" ? (
        <ErrorState
          message="Unable to load mock admin console."
          onRetry={() => void loadAdmin()}
        />
      ) : (
        <>
          <section id="health" className="space-y-3">
            <h2 className="dialo-heading-3">System Health (Mock)</h2>
            <DataTable
              caption="Mock backend component health"
              columns={HEALTH_COLUMNS}
              rows={health}
              getRowKey={(row) => row.id}
            />
          </section>

          <section id="catalogue" className="space-y-3">
            <h2 className="dialo-heading-3">Full Model Catalogue (Mock)</h2>
            <DataTable
              caption="All mock model entries including disabled models"
              columns={ADMIN_MODEL_COLUMNS}
              rows={models}
              getRowKey={(row) => row.id}
            />
          </section>

          <DisabledState
            title="Production Secret & Billing Controls"
            reason="Mock admin shell only. Server-side RBAC, secret references, and live provider controls are implemented in later phases."
          />
        </>
      )}
    </DashboardShell>
  );
}
