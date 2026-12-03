"use client";

import * as React from "react";

import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import { DataTable, type DataTableColumn } from "@/components/patterns/data-table";
import { DisabledState, ErrorState, LoadingState } from "@/components/patterns/state-view";
import { DashboardShell } from "@/components/shells/dashboard-shell";
import { Badge } from "@/components/ui/badge";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import { USER_DASHBOARD_NAV_ITEMS } from "@/lib/navigation";
import {
  services,
  type AccountProfile,
  type CloudHistoryItem,
  type CreditSummary,
} from "@/lib/services";

const HISTORY_COLUMNS: ReadonlyArray<DataTableColumn<CloudHistoryItem>> = [
  {
    id: "title",
    header: "Conversation",
    cell: (row) => <span className="font-medium">{row.title}</span>,
  },
  {
    id: "model",
    header: "Model",
    cell: (row) => <Badge variant="secondary">{row.modelId}</Badge>,
  },
  {
    id: "tokens",
    header: "Tokens",
    align: "right",
    cell: (row) => row.tokenCount,
  },
  {
    id: "createdAt",
    header: "Created",
    align: "right",
    cell: (row) => row.createdAt.slice(0, 10),
  },
];

export default function UserDashboardPage() {
  const [profile, setProfile] = React.useState<AccountProfile | null>(null);
  const [credits, setCredits] = React.useState<CreditSummary | null>(null);
  const [history, setHistory] = React.useState<ReadonlyArray<CloudHistoryItem>>(
    []
  );
  const [status, setStatus] = React.useState<"loading" | "ready" | "error">(
    "loading"
  );

  const fetchDashboard = React.useCallback(async () => {
    const [profileRes, creditsRes, historyRes] = await Promise.all([
      services.account.getProfile(),
      services.account.getCreditSummary(),
      services.account.listCloudHistory(),
    ]);

    if (!profileRes.ok || !creditsRes.ok || !historyRes.ok) {
      setStatus("error");
      return;
    }

    setProfile(profileRes.data);
    setCredits(creditsRes.data);
    setHistory(historyRes.data);
    setStatus("ready");
  }, []);

  const loadDashboard = React.useCallback(async () => {
    setStatus("loading");
    await fetchDashboard();
  }, [fetchDashboard]);

  React.useEffect(() => {
    let active = true;
    void Promise.all([
      services.account.getProfile(),
      services.account.getCreditSummary(),
      services.account.listCloudHistory(),
    ]).then(([profileRes, creditsRes, historyRes]) => {
      if (!active) return;
      if (!profileRes.ok || !creditsRes.ok || !historyRes.ok) {
        setStatus("error");
        return;
      }
      setProfile(profileRes.data);
      setCredits(creditsRes.data);
      setHistory(historyRes.data);
      setStatus("ready");
    });
    return () => {
      active = false;
    };
  }, []);

  const handleToggleOptIn = async () => {
    if (!profile) return;
    const updated = await services.account.updateHistoryOptIn(
      !profile.cloudHistoryOptIn
    );
    if (updated.ok) {
      setProfile(updated.data);
    }
  };

  return (
    <DashboardShell
      areaLabel="User Dashboard"
      roleBadge="User (Mock)"
      navItems={USER_DASHBOARD_NAV_ITEMS}
    >
      {status === "loading" ? (
        <LoadingState label="Loading user dashboard" rows={4} />
      ) : status === "error" || !profile || !credits ? (
        <ErrorState
          message="Unable to load mock user dashboard."
          onRetry={() => void loadDashboard()}
        />
      ) : (
        <>
          <div id="credits" className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
            <Card>
              <CardHeader>
                <CardDescription>Mock Account</CardDescription>
                <CardTitle>{profile.displayName}</CardTitle>
              </CardHeader>
              <CardContent className="text-xs text-muted-foreground">
                {profile.email}
              </CardContent>
            </Card>
            <Card>
              <CardHeader>
                <CardDescription>{credits.unitLabel}</CardDescription>
                <CardTitle>{credits.availableCredits} remaining</CardTitle>
              </CardHeader>
              <CardContent className="text-xs text-muted-foreground">
                {credits.usedCredits} used of {credits.starterGrantCredits} (
                {credits.resetPolicy})
              </CardContent>
            </Card>
            <Card>
              <CardHeader>
                <CardDescription>Optional Cloud History</CardDescription>
                <CardTitle>
                  {profile.cloudHistoryOptIn ? "Opted In" : "Local-Only Default"}
                </CardTitle>
              </CardHeader>
              <CardContent>
                <ConfirmDialog
                  triggerLabel={
                    profile.cloudHistoryOptIn
                      ? "Disable Cloud History"
                      : "Enable Cloud History"
                  }
                  title="Update mock cloud history preference?"
                  description="In production, Cloud history is opt-in only. This mock action toggles local fixture state."
                  onConfirm={handleToggleOptIn}
                />
              </CardContent>
            </Card>
          </div>

          <section id="history" className="space-y-3">
            <h2 className="dialo-heading-3">Cloud History Preview (Mock)</h2>
            <DataTable
              caption="Mock cloud conversation history"
              columns={HISTORY_COLUMNS}
              rows={profile.cloudHistoryOptIn ? history : []}
              getRowKey={(row) => row.id}
              status={profile.cloudHistoryOptIn ? "ready" : "empty"}
              emptyTitle="Cloud history is disabled"
              emptyDescription="Enable opt-in cloud history above to preview mock stored conversations."
            />
          </section>

          <DisabledState
            title="Web AI Chat & Paid Top-Ups Disabled"
            reason="Dialo Cloud beta does not include web inference or payment checkout."
          />
        </>
      )}
    </DashboardShell>
  );
}
