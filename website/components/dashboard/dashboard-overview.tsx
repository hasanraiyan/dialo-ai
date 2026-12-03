"use client";

import Link from "next/link";
import { ArrowUpRight, Coins, Laptop, LockKeyhole, MessagesSquare, Timer, TrendingUp } from "lucide-react";

import { EmptyState } from "@/components/patterns/state-view";
import { Badge } from "@/components/ui/badge";
import { buttonVariants } from "@/components/ui/button";
import { Card, CardContent, CardHeader } from "@/components/ui/card";
import type { CreditSummary, QueryOptions, WebsiteServices } from "@/lib/services";
import { cn } from "@/lib/utils";

import { DashboardHeading, DashboardState, formatCredits, formatTimestamp } from "./dashboard-primitives";
import { useDashboardQuery } from "./dashboard-provider";

async function loadOverview(services: WebsiteServices, options: QueryOptions) {
  if (options.simulateEmpty) return { ok: true, data: null } as const;
  const [profile, balance, usage, transactions, devices, preferences] = await Promise.all([
    services.account.getProfile(options),
    services.account.getCreditSummary(options),
    services.account.listUsage(options),
    services.account.listTransactions(options),
    services.account.listSessions(options),
    services.account.getPreferences(options),
  ]);
  if (!profile.ok) return profile;
  if (!balance.ok) return balance;
  if (!usage.ok) return usage;
  if (!transactions.ok) return transactions;
  if (!devices.ok) return devices;
  if (!preferences.ok) return preferences;
  return {
    ok: true,
    data: {
      profile: profile.data,
      balance: balance.data,
      usage: usage.data.slice(0, 3),
      transactions: transactions.data.slice(0, 3),
      activeDevices: devices.data.filter((device) => device.status === "active").length,
      cloudHistory: preferences.data.cloudHistoryOptIn,
    },
  } as const;
}

const loadBalance = (services: WebsiteServices, options: QueryOptions) =>
  options.simulateEmpty
    ? Promise.resolve({ ok: true, data: null } as const)
    : services.account.getCreditSummary(options);

function CreditBalance({ summary, showLink = false }: { summary: CreditSummary; showLink?: boolean }) {
  const balance = [
    { label: "Available credits", amount: summary.availableCredits, color: "bg-blue-300" },
    { label: "Reserved credits", amount: summary.reservedCredits, color: "bg-amber-300" },
    { label: "Used credits", amount: summary.usedCredits, color: "bg-white/40" },
  ];
  const total = balance.reduce((sum, item) => sum + item.amount, 0);

  return (
    <section aria-label="Credit balance" className="overflow-hidden rounded-xl bg-linear-to-br from-blue-800 via-blue-900 to-slate-950 px-5 py-5 text-white shadow-sm sm:px-7 sm:py-6">
      <div className="grid gap-5 lg:grid-cols-[1fr_1.1fr] lg:items-end">
        <div className="space-y-3">
          <h2 className="flex items-center gap-2 text-sm font-medium text-blue-100">
            <Coins className="size-5" aria-hidden="true" />
            Available credits
          </h2>
          <div className="flex flex-wrap items-baseline gap-x-2.5 gap-y-1">
            <strong className="text-4xl leading-none font-semibold tracking-tight tabular-nums sm:text-5xl">
              {formatCredits(summary.availableCredits)}
            </strong>
            <span className="text-sm text-blue-100">{summary.unitLabel}</span>
          </div>
          {showLink && (
            <Link href="/dashboard/credits" className="inline-flex min-h-8 items-center gap-1 rounded-sm text-sm font-medium text-white underline decoration-blue-300/70 underline-offset-4 hover:decoration-white focus-visible:outline-blue-200">
              Credit breakdown <ArrowUpRight className="size-4" aria-hidden="true" />
            </Link>
          )}
        </div>
        <div className="space-y-3 rounded-lg border border-white/20 bg-white/5 p-4">
          <div className="flex flex-wrap justify-between gap-x-3 gap-y-1 text-xs font-medium text-blue-100">
            <span>Starter grant</span>
            <span className="tabular-nums">{formatCredits(summary.starterGrantCredits)} credits</span>
          </div>
          <div className="flex h-1.5 overflow-hidden rounded-md bg-white/15" aria-hidden="true">
            {balance.map((item) => (
              <span key={item.label} className={item.color} style={{ width: `${total > 0 ? item.amount / total * 100 : 0}%` }} />
            ))}
          </div>
          <dl className="space-y-1.5 text-sm">
            {balance.map((item) => (
              <div key={item.label} className="flex items-start justify-between gap-3">
                <dt className="flex items-center gap-2 text-blue-100">
                  <span className={`${item.color} size-2 shrink-0 rounded-sm`} aria-hidden="true" />
                  {item.label}
                </dt>
                <dd className="font-medium tabular-nums">{formatCredits(item.amount)}</dd>
              </div>
            ))}
          </dl>
        </div>
      </div>
    </section>
  );
}

interface ActivityItem {
  id: string;
  label: string;
  at: string;
  amount: string;
}

function RecentActivity({ title, items, href, linkLabel, empty }: {
  title: string;
  items: readonly ActivityItem[];
  href: string;
  linkLabel: string;
  empty: string;
}) {
  return (
    <Card className="min-w-0 rounded-xl [--card-spacing:--spacing(5)]">
      <CardHeader className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1">
        <h2 className="text-base font-semibold">{title}</h2>
        <Link href={href} className="rounded-sm text-sm font-medium text-foreground underline underline-offset-4">{linkLabel}</Link>
      </CardHeader>
      <CardContent>
        {items.length ? (
          <ul className="divide-y divide-border">
            {items.map((item) => (
              <li key={item.id} className="flex justify-between gap-3 py-2.5 first:pt-0 last:pb-0">
                <div className="min-w-0">
                  <p className="text-sm font-medium">{item.label}</p>
                  <time dateTime={item.at} className="text-xs text-muted-foreground">{formatTimestamp(item.at)}</time>
                </div>
                <span className="shrink-0 text-right text-sm tabular-nums">{item.amount}</span>
              </li>
            ))}
          </ul>
        ) : <p className="text-sm text-muted-foreground">{empty}</p>}
      </CardContent>
    </Card>
  );
}

export function DashboardOverview() {
  const query = useDashboardQuery(loadOverview);

  return (
    <>
      <DashboardHeading title="Overview" description="Review your balance, request activity and account settings." />
      <DashboardState query={query} label="dashboard overview">
        {(data) => data ? (
          <>
            <section aria-label="Preview account" className="flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0">
                <p className="text-xs font-medium text-muted-foreground">Preview account</p>
                <h2 className="text-xl font-semibold tracking-tight">{data.profile.displayName}</h2>
              </div>
              <Link href="/dashboard/profile" className={cn(buttonVariants({ variant: "outline" }), "rounded-md")}>
                View profile <ArrowUpRight className="size-4" aria-hidden="true" />
              </Link>
            </section>
            <CreditBalance summary={data.balance} showLink />

            <div className="grid min-w-0 gap-4 lg:grid-cols-2">
              <RecentActivity title="Recent model usage" href="/dashboard/usage" linkLabel="View usage" empty="No model requests recorded." items={data.usage.map((entry) => ({
                id: entry.id,
                label: entry.modelName,
                at: entry.createdAt,
                amount: `${formatCredits(entry.credits)} credits`,
              }))} />
              <RecentActivity title="Recent account activity" href="/dashboard/transactions" linkLabel="View transactions" empty="No credit transactions recorded." items={data.transactions.map((entry) => ({
                id: entry.id,
                label: entry.description,
                at: entry.createdAt,
                amount: `${entry.credits > 0 ? "+" : ""}${formatCredits(entry.credits)} credits`,
              }))} />
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              <Link href="/dashboard/conversations" className="flex items-center gap-3 rounded-lg border border-border bg-card p-4 hover:border-ring">
                <MessagesSquare className="size-5 shrink-0 text-muted-foreground" aria-hidden="true" />
                <div className="flex-1">
                  <h2 className="text-sm font-medium">Cloud conversation history</h2>
                  <p className="text-xs text-muted-foreground">{data.cloudHistory ? "Opted in for this preview" : "Off · local-only default"}</p>
                </div>
                <ArrowUpRight className="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
              </Link>
              <Link href="/dashboard/sessions" className="flex items-center gap-3 rounded-lg border border-border bg-card p-4 hover:border-ring">
                <Laptop className="size-5 shrink-0 text-muted-foreground" aria-hidden="true" />
                <div className="flex-1">
                  <h2 className="text-sm font-medium">Device sessions</h2>
                  <p className="text-xs text-muted-foreground">{data.activeDevices} active {data.activeDevices === 1 ? "session" : "sessions"}</p>
                </div>
                <ArrowUpRight className="size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
              </Link>
            </div>
          </>
        ) : <EmptyState title="No overview activity" description="Select Fixtures in Preview data to view the example account." />}
      </DashboardState>
    </>
  );
}

export function CreditsView() {
  const query = useDashboardQuery(loadBalance);

  return (
    <>
      <DashboardHeading title="Credits" description="Review how the beta starter grant is allocated." actions={
        <Link href="/dashboard/transactions" className={cn(buttonVariants({ variant: "outline" }), "rounded-md")}>
          Transactions <ArrowUpRight className="size-4" aria-hidden="true" />
        </Link>
      } />
      <DashboardState query={query} label="credits">
        {(summary) => summary ? (
          <>
            <CreditBalance summary={summary} />
            <section aria-labelledby="credit-definitions" className="space-y-3">
              <h2 id="credit-definitions" className="text-base font-semibold">How the balance is counted</h2>
              <ul className="divide-y divide-border rounded-xl border border-border bg-card px-4 sm:px-5">
                {[
                  { label: "Available", description: "Credits ready to use on Cloud requests.", Icon: Coins },
                  { label: "Reserved", description: "Credits held for in-progress requests until they settle.", Icon: Timer },
                  { label: "Used", description: "Credits already charged for settled requests.", Icon: TrendingUp },
                ].map(({ label, description, Icon }) => (
                  <li key={label} className="flex items-start gap-3 py-3">
                    <Icon className="mt-0.5 size-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                    <div><strong className="text-sm font-medium">{label}</strong><p className="text-sm text-muted-foreground">{description}</p></div>
                  </li>
                ))}
              </ul>
            </section>
            <div className="flex items-start gap-3 rounded-lg border border-border bg-muted/35 p-4">
              <LockKeyhole className="mt-0.5 size-5 shrink-0 text-muted-foreground" aria-hidden="true" />
              <div className="space-y-1">
                <h2 className="flex flex-wrap items-center gap-2 text-sm font-semibold">{summary.resetPolicy} <Badge variant="outline" className="rounded-md">Beta</Badge></h2>
                <p className="text-sm text-muted-foreground">Paid top-ups and subscriptions are unavailable in the beta.</p>
              </div>
            </div>
          </>
        ) : <EmptyState title="No credit balance" description="Select Fixtures in Preview data to view the example starter grant." />}
      </DashboardState>
    </>
  );
}
