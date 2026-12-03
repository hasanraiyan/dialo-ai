"use client";

import Link from "next/link";

import { AdminDataBoundary, AdminPageHeading, AdminTable, formatAdminCurrency, formatAdminNumber, formatAdminTimestamp, StatusBadge, useAdminData } from "./admin-ui";

const QUICK_LINKS = [
  { href: "/admin/users", label: "Review accounts", note: "Search, inspect and suspend mock users" },
  { href: "/admin/providers", label: "Provider connections", note: "Operational status and safe reference IDs" },
  { href: "/admin/pricing", label: "Pricing versions", note: "Versioned rates linked to the catalogue" },
  { href: "/admin/credits", label: "Credit reconciliation", note: "Reasoned local grants and deductions" },
];

export function AdminOverview() {
  const query = useAdminData("overview");
  return (
    <AdminDataBoundary query={query} label="operations overview">
      {(data) => (
        <div className="space-y-6">
          <AdminPageHeading
            title="Operations overview"
            description="A read-only pulse across deterministic demo records. Figures and operational signals are synthetic."
            actions={<span className="inline-flex min-h-8 items-center border border-border px-3 text-xs text-muted-foreground">Snapshot · 03 Dec 2026 UTC</span>}
          />

          <section aria-label="Mock service totals" className="grid gap-px border border-border bg-border sm:grid-cols-2 xl:grid-cols-4">
            {[
              { label: "User accounts", value: formatAdminNumber(data.userCount), foot: `${data.activeUsers} active · ${data.suspendedUsers} suspended`, accent: "border-t-primary" },
              { label: "Providers online", value: `${data.enabledProviders} / 3`, foot: "One adapter reporting degraded", accent: "border-t-success" },
              { label: "Active models", value: formatAdminNumber(data.activeModels), foot: "Includes only active catalogue entries", accent: "border-t-info" },
              { label: "Available credits", value: formatAdminNumber(data.creditsAvailable), foot: "Across mock user accounts", accent: "border-t-warning" },
            ].map((item) => (
              <article key={item.label} className={`min-w-0 border-t-2 ${item.accent} bg-card p-4 sm:p-5`}>
                <p className="text-xs font-medium text-muted-foreground">{item.label}</p>
                <p className="mt-2 text-3xl font-semibold tracking-tight tabular-nums">{item.value}</p>
                <p className="mt-1 text-xs text-muted-foreground">{item.foot}</p>
              </article>
            ))}
          </section>

          <div className="grid min-w-0 gap-5 xl:grid-cols-[1.25fr_0.75fr]">
            <section aria-labelledby="operational-health-title" className="min-w-0 space-y-3">
              <div className="flex items-end justify-between gap-3">
                <div>
                  <h3 id="operational-health-title" className="text-base font-semibold">Operational health</h3>
                  <p className="text-xs text-muted-foreground">Simulated components · not live monitoring</p>
                </div>
                <span className="text-xs text-muted-foreground">Latency</span>
              </div>
              <AdminTable caption="Mock operational health" columns={["Component", "Status", "Latency", "Signal"]}>
                {data.operationalHealth.map((item) => (
                  <tr key={item.name} className="border-b border-border last:border-0">
                    <td className="px-3 py-3 text-sm font-medium">{item.name}</td>
                    <td className="px-3 py-3"><StatusBadge>{item.status}</StatusBadge></td>
                    <td className="px-3 py-3 text-sm tabular-nums">{item.latencyMs} ms</td>
                    <td className="max-w-48 px-3 py-3 text-xs text-muted-foreground">{item.note}</td>
                  </tr>
                ))}
              </AdminTable>
            </section>

            <section aria-labelledby="usage-snapshot-title" className="min-w-0 border border-border bg-card p-4 sm:p-5">
              <div className="flex items-start justify-between gap-3">
                <div>
                  <h3 id="usage-snapshot-title" className="text-base font-semibold">Today’s activity</h3>
                  <p className="text-xs text-muted-foreground">Synthetic aggregate · UTC</p>
                </div>
                <Link href="/admin/usage" className="text-xs font-medium text-primary underline underline-offset-4">Explore</Link>
              </div>
              <div className="mt-5 grid grid-cols-2 gap-3">
                <div className="border-l-2 border-primary pl-3">
                  <p className="text-xs text-muted-foreground">Requests</p>
                  <p className="mt-1 text-2xl font-semibold tabular-nums">{formatAdminNumber(data.usageToday)}</p>
                </div>
                <div className="border-l-2 border-warning pl-3">
                  <p className="text-xs text-muted-foreground">Provider spend</p>
                  <p className="mt-1 text-2xl font-semibold tabular-nums">{formatAdminCurrency(data.spendToday)}</p>
                </div>
              </div>
              <div className="mt-5 flex h-16 items-end gap-1 border-b border-border pb-1" aria-label="Illustrative request volume by hour">
                {[26, 42, 34, 57, 48, 73, 51, 91, 67, 82, 61, 100].map((height, index) => (
                  <span key={index} aria-hidden="true" className={`flex-1 ${index === 7 ? "bg-primary" : "bg-primary/25"}`} style={{ height: `${height}%` }} />
                ))}
              </div>
              <p className="mt-2 text-[11px] text-muted-foreground">Illustrative hourly profile · no raw request content</p>
            </section>
          </div>

          <div className="grid min-w-0 gap-5 xl:grid-cols-[0.85fr_1.15fr]">
            <section aria-labelledby="quick-actions-title" className="space-y-3">
              <div>
                <h3 id="quick-actions-title" className="text-base font-semibold">Operator shortcuts</h3>
                <p className="text-xs text-muted-foreground">Navigate the local admin rehearsal.</p>
              </div>
              <ul className="divide-y divide-border border border-border bg-card">
                {QUICK_LINKS.map((item) => (
                  <li key={item.href}>
                    <Link href={item.href} className="flex min-h-16 items-center justify-between gap-4 px-4 py-3 hover:bg-muted/40 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-ring">
                      <span>
                        <span className="block text-sm font-medium">{item.label}</span>
                        <span className="mt-0.5 block text-xs text-muted-foreground">{item.note}</span>
                      </span>
                      <span aria-hidden="true" className="text-primary">↗</span>
                    </Link>
                  </li>
                ))}
              </ul>
            </section>

            <section aria-labelledby="recent-actions-title" className="min-w-0 space-y-3">
              <div className="flex items-end justify-between gap-3">
                <div>
                  <h3 id="recent-actions-title" className="text-base font-semibold">Recent actions</h3>
                  <p className="text-xs text-muted-foreground">Local fixture history and preview mutations.</p>
                </div>
                <Link href="/admin/audit" className="text-xs font-medium text-primary underline underline-offset-4">Full audit</Link>
              </div>
              <AdminTable caption="Recent mock administrative actions" columns={["Action", "Actor", "Reason", "Time"]}>
                {data.recentActions.map((entry) => (
                  <tr key={entry.id} className="border-b border-border last:border-0">
                    <td className="px-3 py-3 text-xs font-medium">{entry.action}</td>
                    <td className="px-3 py-3 text-xs">{entry.actor}</td>
                    <td className="max-w-48 px-3 py-3 text-xs text-muted-foreground">{entry.reason}</td>
                    <td className="px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(entry.timestamp)}</td>
                  </tr>
                ))}
              </AdminTable>
            </section>
          </div>

          <aside className="border-l-2 border-info bg-info/5 p-4 text-sm">
            <p className="font-medium">Preview boundary</p>
            <p className="mt-1 text-xs leading-relaxed text-muted-foreground">
              This console is a local-only UI rehearsal, not proof of identity, authorization, billing, provider availability, or production health.
            </p>
          </aside>
        </div>
      )}
    </AdminDataBoundary>
  );
}
