"use client";

import * as React from "react";
import Link from "next/link";
import { ArrowRight, Layers, ShieldCheck, Smartphone } from "lucide-react";

import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import { DataTable, type DataTableColumn } from "@/components/patterns/data-table";
import { FormField } from "@/components/patterns/form-field";
import {
  DisabledState,
  EmptyState,
  ErrorState,
  LoadingState,
} from "@/components/patterns/state-view";
import { PublicShell } from "@/components/shells/public-shell";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { services, type ModelCatalogueItem } from "@/lib/services";

const MODEL_COLUMNS: ReadonlyArray<DataTableColumn<ModelCatalogueItem>> = [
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
    id: "capabilities",
    header: "Capabilities",
    cell: (row) => (
      <div className="flex flex-wrap gap-1">
        {row.capabilities.map((cap) => (
          <Badge key={cap} variant="secondary">
            {cap}
          </Badge>
        ))}
      </div>
    ),
  },
  {
    id: "credits",
    header: "Credits / Req",
    align: "right",
    cell: (row) => row.creditsPerRequest,
  },
];

export default function HomePage() {
  const [models, setModels] = React.useState<ReadonlyArray<ModelCatalogueItem>>(
    []
  );
  const [tableStatus, setTableStatus] = React.useState<
    "loading" | "ready" | "empty" | "error"
  >("loading");
  const [workspaceName, setWorkspaceName] = React.useState("Dialo Beta");
  const [formError, setFormError] = React.useState<string | undefined>(
    undefined
  );
  const [dialogStatus, setDialogStatus] = React.useState<string>("");

  const fetchModels = React.useCallback(async () => {
    const result = await services.catalogue.listModels();
    if (result.ok) {
      setModels(result.data);
      setTableStatus(result.data.length === 0 ? "empty" : "ready");
    } else {
      setTableStatus("error");
    }
  }, []);

  const reloadModels = React.useCallback(async () => {
    setTableStatus("loading");
    await fetchModels();
  }, [fetchModels]);

  React.useEffect(() => {
    let active = true;
    void services.catalogue.listModels().then((result) => {
      if (!active) return;
      if (result.ok) {
        setModels(result.data);
        setTableStatus(result.data.length === 0 ? "empty" : "ready");
      } else {
        setTableStatus("error");
      }
    });
    return () => {
      active = false;
    };
  }, []);

  const handleWorkspaceChange = (value: string) => {
    setWorkspaceName(value);
    if (value.trim().length < 2) {
      setFormError("Workspace label must be at least 2 characters.");
    } else {
      setFormError(undefined);
    }
  };

  return (
    <PublicShell>
      <section className="border-b border-border bg-muted/20 py-14 sm:py-20">
        <div className="dialo-container space-y-6">
          <Badge variant="outline">Dialo Cloud v1 — Phase 11A</Badge>
          <div className="max-w-3xl space-y-4">
            <h1 className="dialo-heading-1">
              Website Foundation &amp; Design System
            </h1>
            <p className="dialo-body-muted text-base sm:text-lg">
              Responsive public, user, and admin shells backed by typed service
              interfaces and deterministic mock fixtures. Built for Dialo Cloud
              without live backend requests, Google auth, web chat, or billing
              UI.
            </p>
          </div>
          <div className="flex flex-wrap gap-3">
            <Link
              href="/dashboard"
              className="inline-flex h-10 items-center justify-center gap-2 rounded-lg bg-primary px-4 text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            >
              <span>Open User Dashboard</span>
              <ArrowRight className="size-4" aria-hidden="true" />
            </Link>
            <Link
              href="/admin"
              className="inline-flex h-10 items-center justify-center gap-2 rounded-lg border border-border bg-background px-4 text-sm font-medium text-foreground transition-colors hover:bg-muted focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring"
            >
              <span>Open Admin Console</span>
            </Link>
          </div>
        </div>
      </section>

      <section className="dialo-container py-12 space-y-10">
        <div className="grid gap-4 md:grid-cols-3">
          <Card>
            <CardHeader>
              <Smartphone className="size-5 text-primary" aria-hidden="true" />
              <CardTitle className="mt-2">Android-First Boundary</CardTitle>
              <CardDescription>
                Dialo Android retains personal agent orchestration, SIM calls,
                and BYOK. Website focuses on account and admin visibility.
              </CardDescription>
            </CardHeader>
          </Card>
          <Card>
            <CardHeader>
              <Layers className="size-5 text-primary" aria-hidden="true" />
              <CardTitle className="mt-2">Typed Mock Services</CardTitle>
              <CardDescription>
                UI components consume typed service interfaces backed by
                deterministic fixtures, ready for Phase 11B/11C API wiring.
              </CardDescription>
            </CardHeader>
          </Card>
          <Card>
            <CardHeader>
              <ShieldCheck className="size-5 text-primary" aria-hidden="true" />
              <CardTitle className="mt-2">Accessible Primitives</CardTitle>
              <CardDescription>
                Keyboard navigation, focus-visible rings, semantic landmarks,
                and light/dark/system theme persistence.
              </CardDescription>
            </CardHeader>
          </Card>
        </div>

        <div className="space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="dialo-heading-2">Mock Model Catalogue</h2>
              <p className="dialo-body-muted">
                Served via <code>services.catalogue.listModels()</code>.
              </p>
            </div>
            <div className="flex flex-wrap gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                onClick={() => void reloadModels()}
              >
                Ready
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                onClick={() => setTableStatus("loading")}
              >
                Loading
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                onClick={() => setTableStatus("empty")}
              >
                Empty
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                onClick={() => setTableStatus("error")}
              >
                Error
              </Button>
            </div>
          </div>

          <DataTable
            caption="Available mock AI models"
            columns={MODEL_COLUMNS}
            rows={models}
            getRowKey={(row) => row.id}
            status={tableStatus}
            onRetry={() => void reloadModels()}
          />
        </div>

        <div className="grid gap-6 lg:grid-cols-2">
          <Card>
            <CardHeader>
              <CardTitle>Accessible Form &amp; Dialog Pattern</CardTitle>
              <CardDescription>
                Semantic labels, validation feedback, and keyboard-accessible
                confirmation dialog.
              </CardDescription>
            </CardHeader>
            <CardContent className="space-y-4">
              <FormField
                id="demo-workspace-name"
                label="Workspace label"
                hint="Used in mock preview headers only."
                error={formError}
                required
              >
                {(controlProps) => (
                  <Input
                    {...controlProps}
                    value={workspaceName}
                    onChange={(event) =>
                      handleWorkspaceChange(event.target.value)
                    }
                  />
                )}
              </FormField>

              <div className="flex flex-wrap items-center gap-3">
                <ConfirmDialog
                  triggerLabel="Confirm Mock Action"
                  title="Apply mock preference?"
                  description="This demonstrates the accessible AlertDialog pattern without mutating backend state."
                  confirmDisabled={Boolean(formError)}
                  onConfirm={() => {
                    setDialogStatus(
                      `Confirmed mock action for "${workspaceName}".`
                    );
                  }}
                />
                {dialogStatus ? (
                  <span role="status" className="text-xs text-muted-foreground">
                    {dialogStatus}
                  </span>
                ) : null}
              </div>
            </CardContent>
          </Card>

          <div className="space-y-4">
            <LoadingState label="Example loading state" rows={2} />
            <EmptyState
              title="Example empty state"
              description="Shown when a user has no opted-in cloud conversations."
            />
            <ErrorState message="Example error state with retry action." />
            <DisabledState
              title="Payment & Billing (Disabled in Beta)"
              reason="No payment gateway, checkout, or paid top-ups are enabled in beta."
            />
          </div>
        </div>
      </section>
    </PublicShell>
  );
}
