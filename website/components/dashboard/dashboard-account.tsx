"use client";

import { MockWaterfall } from "./mock-waterfall";
import { useRef, useState, type Ref } from "react";
import Link from "next/link";
import { ArrowUpRight, Cloud, Fingerprint, LogIn, Monitor, Shield, Trash2 } from "lucide-react";

import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import { EmptyState } from "@/components/patterns/state-view";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Badge } from "@/components/ui/badge";
import { Button, buttonVariants } from "@/components/ui/button";
import { Card, CardContent, CardHeader } from "@/components/ui/card";
import { Switch } from "@/components/ui/switch";
import type { AccountPreferences, DeviceSession, QueryOptions, WebsiteServices } from "@/lib/services";
import { cn } from "@/lib/utils";

import { DashboardHeading, DashboardState, formatTimestamp } from "./dashboard-primitives";
import { useDashboard, useDashboardQuery } from "./dashboard-provider";

const loadProfile = (services: WebsiteServices, options: QueryOptions) =>
  options.simulateEmpty ? Promise.resolve({ ok: true, data: null } as const) : services.account.getProfile(options);
const loadPreferences = (services: WebsiteServices, options: QueryOptions) =>
  options.simulateEmpty ? Promise.resolve({ ok: true, data: null } as const) : services.account.getPreferences(options);
const loadSessions = (services: WebsiteServices, options: QueryOptions) => services.account.listSessions(options);
const loadTraces = (services: WebsiteServices, options: QueryOptions) => services.account.listTraces(options);

type Notice = { kind: "success" | "error"; message: string };

function ActionNotice({ notice, noticeRef }: { notice: Notice | null; noticeRef?: Ref<HTMLParagraphElement> }) {
  if (notice?.kind === "error") {
    return <p role="alert" className="rounded-lg border border-destructive/30 bg-destructive/5 px-4 py-3 text-sm">{notice.message}</p>;
  }
  return (
    <p role="status" ref={noticeRef} tabIndex={noticeRef ? -1 : undefined} className={notice ? "rounded-lg border border-border bg-muted/40 px-4 py-3 text-sm" : "sr-only"}>
      {notice?.message}
    </p>
  );
}

export function ProfileView() {
  const query = useDashboardQuery(loadProfile);
  return (
    <>
      <DashboardHeading title="Profile" description="View the account details used in this preview." />
      <DashboardState query={query} label="profile">
        {(profile) => profile ? (
          <Card className="max-w-2xl rounded-xl [--card-spacing:--spacing(5)]">
            <CardHeader className="flex items-center gap-3 border-b border-border">
              <Avatar size="lg" aria-hidden="true" className="size-12">
                <AvatarFallback className="bg-blue-100 font-semibold text-blue-900 dark:bg-blue-950 dark:text-blue-100">
                  {profile.displayName.split(/\s+/).slice(0, 2).map((part) => part.slice(0, 1)).join("").toUpperCase()}
                </AvatarFallback>
              </Avatar>
              <div className="min-w-0">
                <h2 className="text-lg font-semibold">{profile.displayName}</h2>
                <p className="text-xs text-muted-foreground">Preview account</p>
              </div>
            </CardHeader>
            <CardContent>
              <dl className="grid gap-4 text-sm sm:grid-cols-2">
                <div><dt className="text-muted-foreground">Email address</dt><dd className="mt-1 font-medium break-all">{profile.email}</dd></div>
                <div>
                  <dt className="text-muted-foreground">Account status</dt>
                  <dd className="mt-1"><Badge variant="secondary" className="rounded-md capitalize">{profile.status}</Badge></dd>
                </div>
                <div>
                  <dt className="text-muted-foreground">Created</dt>
                  <dd className="mt-1 font-medium"><time dateTime={profile.createdAt}>{formatTimestamp(profile.createdAt)}</time></dd>
                </div>
                <div><dt className="text-muted-foreground">Account role</dt><dd className="mt-1 font-medium capitalize">{profile.role}</dd></div>
              </dl>
            </CardContent>
          </Card>
        ) : <EmptyState title="No profile data" description="Select Fixtures in Preview data to see the example profile." />}
      </DashboardState>
    </>
  );
}

export function SessionsView() {
  const query = useDashboardQuery(loadSessions);
  const { services } = useDashboard();
  const [revokedIds, setRevokedIds] = useState<ReadonlySet<string>>(() => new Set());
  const [notice, setNotice] = useState<Notice | null>(null);
  const [pending, setPending] = useState(false);
  const noticeRef = useRef<HTMLParagraphElement>(null);

  async function revoke(device: DeviceSession) {
    setPending(true);
    try {
      const profile = await services.account.getProfile();
      if (!profile.ok) {
        setNotice({ kind: "error", message: profile.error.message });
        return;
      }
      const result = await services.account.revokeSession(profile.data.id, device.id);
      if (!result.ok) {
        setNotice({ kind: "error", message: result.error.message });
        return;
      }
      setRevokedIds((ids) => new Set([...ids, device.id]));
      setNotice({ kind: "success", message: `${device.deviceLabel} was revoked in this preview.` });
      requestAnimationFrame(() => noticeRef.current?.focus());
    } catch {
      setNotice({ kind: "error", message: "Unable to update the preview session. Try again." });
    } finally {
      setPending(false);
    }
  }

  return (
    <>
      <DashboardHeading title="Sessions" description="Review devices and revoke access in the isolated preview." />
      <ActionNotice notice={notice} noticeRef={noticeRef} />
      <DashboardState query={query} label="device sessions" emptyTitle="No device sessions" emptyDescription="There are no devices in this preview state.">
        {(devices) => (
          <ul className="divide-y divide-border rounded-xl border border-border bg-card">
            {devices.map((device) => {
              const revoked = device.status === "revoked" || revokedIds.has(device.id);
              return (
                <li key={device.id} className="flex flex-wrap items-center justify-between gap-4 p-4 sm:p-5">
                  <div className="flex min-w-0 flex-1 items-start gap-3">
                    <span className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-muted text-muted-foreground">
                      <Monitor aria-hidden="true" className="size-5" />
                    </span>
                    <div className="min-w-0 space-y-2">
                      <div className="flex flex-wrap items-center gap-2">
                        <h2 className="font-medium break-words">{device.deviceLabel}</h2>
                        {device.current && <Badge variant="outline" className="rounded-md">Current device</Badge>}
                        <Badge variant={revoked ? "outline" : "secondary"} className="rounded-md">{revoked ? "Revoked" : "Active"}</Badge>
                      </div>
                      <dl className="grid gap-x-5 gap-y-1 text-xs sm:grid-cols-2">
                        <div><dt className="text-muted-foreground">Created</dt><dd className="mt-0.5"><time dateTime={device.createdAt}>{formatTimestamp(device.createdAt)}</time></dd></div>
                        <div><dt className="text-muted-foreground">Last active</dt><dd className="mt-0.5"><time dateTime={device.lastActiveAt}>{formatTimestamp(device.lastActiveAt)}</time></dd></div>
                      </dl>
                    </div>
                  </div>
                  {!device.current && !revoked && (
                    <div className="w-full pl-12 sm:w-auto sm:pl-0">
                      <ConfirmDialog
                        triggerLabel={`Revoke ${device.deviceLabel}`}
                        triggerDisabled={pending}
                        title={`Revoke ${device.deviceLabel}?`}
                        description="This ends access for the mock device in the current preview. Your current device stays active."
                        confirmLabel="Revoke session"
                        confirmVariant="destructive"
                        confirmDisabled={pending}
                        onConfirm={() => revoke(device)}
                      />
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        )}
      </DashboardState>
    </>
  );
}

const consentItems = [
  {
    field: "cloudHistoryOptIn",
    title: "Cloud conversation history",
    description: "Allow the preview to show saved Cloud conversations. SIM calls, transcripts and private memory stay on your device.",
    Icon: Cloud,
  },
  {
    field: "traceContentOptIn",
    title: "Trace content",
    description: "Allow optional sensitive trace content in the preview preference. Request and timing metadata are a separate category.",
    Icon: Fingerprint,
  },
] as const;

export function PreferencesView() {
  const query = useDashboardQuery(loadPreferences);
  const { services } = useDashboard();
  const [changes, setChanges] = useState<Partial<AccountPreferences>>({});
  const [pending, setPending] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);

  async function updateConsent(field: keyof AccountPreferences, checked: boolean) {
    if (pending) return;
    setPending(true);
    try {
      const result = field === "cloudHistoryOptIn"
        ? await services.account.updateHistoryOptIn(checked)
        : await services.account.updateTraceConsent(checked);
      if (!result.ok) {
        setNotice({ kind: "error", message: result.error.message });
        return;
      }
      setChanges((current) => ({ ...current, [field]: checked }));
      setNotice({ kind: "success", message: "Preference saved in this preview." });
    } catch {
      setNotice({ kind: "error", message: "Unable to save the preview preference. Try again." });
    } finally {
      setPending(false);
    }
  }

  return (
    <>
      <DashboardHeading title="Preferences" description="Manage the two independent privacy choices for this preview." />
      <ActionNotice notice={notice} />
      <DashboardState query={query} label="preferences">
        {(prefs) => prefs ? (
          <div className="grid gap-4">
            {consentItems.map(({ field, title, description, Icon }) => {
              const checked = changes[field] ?? prefs[field];
              return (
                <section key={field} aria-labelledby={`${field}-title`} className="flex items-start justify-between gap-3 rounded-xl border border-border bg-card p-4 sm:gap-5 sm:p-5">
                  <Icon className="mt-0.5 size-5 shrink-0 text-muted-foreground" aria-hidden="true" />
                  <div className="min-w-0 flex-1">
                    <h2 id={`${field}-title`} className="text-sm font-semibold sm:text-base">{title}</h2>
                    <p id={`${field}-description`} className="mt-1 max-w-xl text-sm leading-relaxed text-muted-foreground">{description}</p>
                    {field === "traceContentOptIn" && (
                      <Link href="/dashboard/traces" className="mt-2 inline-flex min-h-6 items-center gap-1 rounded-sm text-sm font-medium underline underline-offset-4">
                        Trace preview <ArrowUpRight className="size-4" aria-hidden="true" />
                      </Link>
                    )}
                  </div>
                  <div className="flex shrink-0 items-center gap-2 pt-1">
                    <span className="text-xs font-medium text-muted-foreground" aria-hidden="true">{checked ? "On" : "Off"}</span>
                    <Switch
                      aria-labelledby={`${field}-title`}
                      aria-describedby={`${field}-description`}
                      checked={checked}
                      onCheckedChange={(value) => void updateConsent(field, value)}
                      aria-disabled={pending}
                    />
                  </div>
                </section>
              );
            })}
          </div>
        ) : <EmptyState title="No privacy settings to preview" description="Select Fixtures in Preview data to edit the example preferences." />}
      </DashboardState>
    </>
  );
}

export function AccountView() {
  const query = useDashboardQuery(loadProfile);
  const { services } = useDashboard();
  const [notice, setNotice] = useState<Notice | null>(null);
  const [pending, setPending] = useState(false);

  async function rehearse(accountId: string) {
    setPending(true);
    try {
      const result = await services.account.previewAccountDeletion(accountId);
      setNotice(result.ok
        ? { kind: "success", message: "Confirmation preview completed. Your account and preview data remain available." }
        : { kind: "error", message: result.error.message });
    } catch {
      setNotice({ kind: "error", message: "Unable to complete the confirmation preview. Try again." });
    } finally {
      setPending(false);
    }
  }

  return (
    <>
      <DashboardHeading title="Account" description="Review the preview account and its deletion controls." />
      <ActionNotice notice={notice} />
      <DashboardState query={query} label="account settings">
        {(profile) => profile ? (
          <>
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-border bg-card p-4">
              <div><h2 className="text-sm font-medium">{profile.displayName}</h2><p className="text-xs break-all text-muted-foreground">{profile.email}</p></div>
              <Link href="/dashboard/profile" className="rounded-sm text-sm font-medium underline underline-offset-4">View profile</Link>
            </div>
            <section aria-labelledby="delete-title" className="space-y-4 rounded-xl border border-destructive/35 bg-card p-5">
              <div className="flex items-start gap-3">
                <span className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-destructive/10 text-destructive"><Trash2 aria-hidden="true" className="size-5" /></span>
                <div className="space-y-1">
                  <h2 id="delete-title" className="text-base font-semibold">Delete Cloud account</h2>
                  <p className="max-w-2xl text-sm leading-relaxed text-muted-foreground">Account deletion is permanent. It would remove your Cloud profile and stored history, and revoke access on all devices.</p>
                  <p id="delete-preview-notice" className="pt-1 text-sm font-medium">Real account deletion is unavailable in this preview.</p>
                </div>
              </div>
              <div className="flex flex-wrap gap-2">
                <Button type="button" variant="destructive" disabled className="rounded-md" aria-describedby="delete-preview-notice">Delete account</Button>
                <ConfirmDialog
                  triggerLabel="Preview deletion confirmation"
                  title="Preview account deletion?"
                  description="Rehearse confirming permanent account deletion. The preview leaves your account and fixture data intact."
                  confirmLabel="Confirm preview"
                  confirmVariant="destructive"
                  confirmDisabled={pending}
                  onConfirm={() => rehearse(profile.id)}
                />
              </div>
            </section>
          </>
        ) : <EmptyState title="No preview account" description="Select Fixtures in Preview data to rehearse the account controls." />}
      </DashboardState>
    </>
  );
}

export function TracesView() {
  const [selection, setSelection] = useState<string>();
  const query = useDashboardQuery(loadTraces);
  return (
    <>
      <DashboardHeading title="Traces" description="Preview example request metadata. Inspect synthetic span timing and metadata." actions={
        <Link href="/dashboard/preferences" className={cn(buttonVariants({ variant: "outline" }), "rounded-md")}>Privacy preferences</Link>
      } />
      <DashboardState query={query} label="trace preview" emptyTitle="No trace fixtures" emptyDescription="Example request metadata appears here when fixtures are available.">
        {(traces) => (
          <ul className="divide-y divide-border rounded-xl border border-border bg-card">
            {traces.map((trace) => (
              <li key={trace.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3.5 sm:px-5">
                <div className="min-w-0">
                  <h2 className="text-sm font-medium">{trace.label}</h2>
                  <p className="flex flex-wrap gap-x-3 text-xs text-muted-foreground"><code>{trace.requestId}</code><time dateTime={trace.createdAt}>{formatTimestamp(trace.createdAt)}</time></p>
                </div>
                <Button variant="outline" onClick={() => setSelection(trace.id)}>Inspect</Button>
              </li>
            ))}
          </ul>
        )}
      </DashboardState>
      {selection && query.status === "ready" && query.data.some((trace) => trace.id === selection) && <MockWaterfall id={selection} />}
    </>
  );
}

export function SignInView() {
  return (
    <>
      <DashboardHeading title="Google sign-in preview" description="Preview the entry point for future Dialo Cloud sign-in." />
      <Card className="max-w-lg rounded-xl [--card-spacing:--spacing(5)]">
        <CardHeader className="space-y-2">
          <span className="flex size-9 items-center justify-center rounded-lg bg-blue-100 text-blue-900 dark:bg-blue-950 dark:text-blue-100"><Shield aria-hidden="true" className="size-5" /></span>
          <h2 className="text-lg font-semibold">Sign in to Dialo Cloud</h2>
          <p id="sign-in-unavailable" className="text-sm leading-relaxed text-muted-foreground">Google sign-in is unavailable in this preview. Open the dashboard preview to explore the mock account.</p>
        </CardHeader>
        <CardContent className="flex flex-wrap gap-2">
          <Button type="button" disabled variant="outline" className="rounded-md" aria-describedby="sign-in-unavailable"><LogIn aria-hidden="true" /> Continue with Google</Button>
          <Link href="/dashboard" className={cn(buttonVariants({ variant: "outline" }), "rounded-md")}>Open dashboard preview <ArrowUpRight aria-hidden="true" /></Link>
        </CardContent>
      </Card>
    </>
  );
}
