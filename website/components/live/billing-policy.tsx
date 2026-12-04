"use client";

import { useId, useState } from "react";
import Link from "next/link";

import { FormField } from "@/components/patterns/form-field";
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Button, buttonVariants } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ApiError, apiMessage, queryString } from "@/lib/live-api";

import { Data, Records, date } from "./data";
import { Operation } from "./operation";
import type { ManagedProvider } from "./provider-management";
import { useSession } from "./session";

const settingsFields = [
  { key: "user_requests_per_minute", label: "Requests per user per minute", max: 1_000_000 },
  { key: "model_requests_per_minute", label: "Requests per model per minute", max: 1_000_000 },
  { key: "capability_requests_per_minute", label: "Requests per capability per minute", max: 1_000_000 },
  { key: "live_session_seconds", label: "Live session limit in seconds", max: 480 },
  { key: "history_retention_days", label: "History retention in days", max: 3650 },
  { key: "trace_retention_days", label: "Trace retention in days", max: 3650 },
] as const;

type SettingKey = typeof settingsFields[number]["key"];
type Policy = {
  version: number;
  settings: Record<SettingKey, number> & { global_cap_usd: string; provider_caps_usd: Record<string, string> };
  starter: { amount_microcredits_exact: string; expiry_days: number | null };
};

type Draft = Record<SettingKey | "global" | "starter" | "expiry" | `provider:${string}`, string>;
type AuditEvent = {
  id: string;
  actor_id: string;
  reason: string;
  created_at: string;
  change: { version?: number; changed_provider_ids?: string[] };
};

const usdRule = /^(?:0|[1-9]\d{0,9})(?:\.\d{1,10})?$/;
const usdHint = "Use up to 10 digits before and after the decimal point.";
const panelClass = "min-w-0 space-y-5 rounded-xl border border-border bg-card p-4 sm:p-5";

function policyValues(policy: Policy): Draft {
  const settings = Object.fromEntries(settingsFields.map(({ key }) => [key, String(policy.settings[key])])) as Record<SettingKey, string>;
  return {
    ...settings,
    global: policy.settings.global_cap_usd,
    starter: policy.starter.amount_microcredits_exact,
    expiry: String(policy.starter.expiry_days ?? ""),
    ...Object.fromEntries(Object.entries(policy.settings.provider_caps_usd).map(([id, cap]) => [`provider:${id}`, cap])),
  };
}

function whole(value: string, max: number) {
  return /^\d{1,7}$/.test(value) && Number(value) >= 1 && Number(value) <= max;
}

function validation(values: Draft) {
  const errors: Partial<Record<keyof Draft, string>> = {};
  if (!/^\d{1,19}$/.test(values.starter) || BigInt(values.starter) > BigInt("9000000000000000000")) {
    errors.starter = "Enter 0 to 9,000,000,000,000,000,000 microcredits as a whole number.";
  }
  if (values.expiry !== "" && !whole(values.expiry, 3650)) errors.expiry = "Enter 1 to 3,650 days or leave blank.";
  if (!usdRule.test(values.global)) errors.global = usdHint;
  for (const { key, max } of settingsFields) {
    if (!whole(values[key], max)) errors[key] = `Enter a whole number from 1 to ${max.toLocaleString("en-US")}.`;
  }
  for (const [key, value] of Object.entries(values)) {
    if (key.startsWith("provider:") && value !== "" && !usdRule.test(value)) errors[key as keyof Draft] = usdHint;
  }
  return errors;
}

function ProviderCaps({ values, errors, change, saving }: {
  values: Draft;
  errors: ReturnType<typeof validation>;
  change: (key: keyof Draft, value: string) => void;
  saving: boolean;
}) {
  const id = useId();
  const [page, setPage] = useState(0);
  const size = 25;
  const path = "/admin/providers" + queryString({ limit: size, offset: page * size });
  return <fieldset className="min-w-0 space-y-3">
    <legend className="text-base font-semibold">Per-provider USD caps</legend>
    <p className="text-sm text-muted-foreground">A blank or zero cap denies spending for that provider, including newly added providers.</p>
    <Data<ManagedProvider[]> path={path}>{(providers) => <>
      {!providers.length && <p role="status" className="text-sm text-muted-foreground">
        {page === 0 ? "No providers are configured yet." : "No more providers."}
      </p>}
      <div className="grid gap-3 md:grid-cols-2 xl:grid-cols-3">
        {providers.map((provider) => {
          const key = `provider:${provider.id}` as const;
          return <FormField key={provider.id} id={`${id}-${provider.id}`} className="min-w-0 rounded-lg border p-3 [overflow-wrap:anywhere]"
            label={`USD cap for ${provider.display_name} (${provider.id})`} error={errors[key]}>
            {(props) => <Input {...props} disabled={saving} inputMode="decimal" maxLength={21} value={values[key] ?? ""}
              onChange={(event) => change(key, event.target.value)} />}
          </FormField>;
        })}
      </div>
      {(page > 0 || providers.length === size) && <div className="flex flex-wrap gap-2" aria-label="Provider cap pages" role="group">
        <Button variant="outline" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous providers</Button>
        <Button variant="outline" disabled={providers.length < size} onClick={() => setPage(page + 1)}>Next providers</Button>
      </div>}
    </>}</Data>
  </fieldset>;
}

function fieldLabel(key: keyof Draft) {
  if (key.startsWith("provider:")) return `USD cap for ${key.slice(9)}`;
  if (key === "global") return "Global USD cap";
  if (key === "starter") return "Starter grant in microcredits";
  if (key === "expiry") return "Starter expiry in days";
  return settingsFields.find((field) => field.key === key)?.label ?? key;
}

function PolicyEditor({ initial, onSaved }: { initial: Policy; onSaved: () => void }) {
  const { api } = useSession();
  const id = useId();
  const [policy, setPolicy] = useState(initial);
  const [values, setValues] = useState(() => policyValues(initial));
  const [conflict, setConflict] = useState<{ latest?: Policy; error?: string }>();
  const [saving, setSaving] = useState(false);
  const [notice, setNotice] = useState("");
  const errors = validation(values);
  const original = policyValues(policy);
  const edited = (Object.keys(values) as (keyof Draft)[]).filter((key) => values[key] !== (original[key] ?? ""));

  function change(key: keyof Draft, value: string) {
    setValues((current) => ({ ...current, [key]: value }));
    setNotice("");
  }

  async function fetchCurrent(stale = true) {
    setConflict({});
    try {
      const latest = await api.request<Policy>("/admin/settings");
      if (!stale && latest.version === policy.version) {
        setConflict(undefined);
        setNotice("You're reviewing the current policy.");
        return;
      }
      setConflict({ latest });
    } catch (error) {
      setConflict({ error: apiMessage(error) });
    }
  }

  const latest = conflict?.latest;
  const latestValues = latest ? policyValues(latest) : undefined;

  function review(keepEdits: boolean) {
    if (!latest || !latestValues) return;
    const rebased = { ...latestValues };
    if (keepEdits) for (const key of edited) rebased[key] = values[key];
    setPolicy(latest);
    setValues(rebased);
    setConflict(undefined);
    setNotice(keepEdits ? "Your edits are ready to review against the current policy. Confirm and save to apply them." : "Current policy loaded.");
  }

  function control(key: keyof Draft, label: string, hint?: string, decimal = false) {
    return <FormField key={key} id={`${id}-${key}`} label={label} hint={hint} error={errors[key]} className="min-w-0">
      {(props) => <Input {...props} disabled={saving} inputMode={decimal ? "decimal" : "numeric"}
        value={values[key]} onChange={(event) => change(key, event.target.value)} />}
    </FormField>;
  }

  return <>
    <section className={panelClass} aria-labelledby={`${id}-heading`}>
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <h2 id={`${id}-heading`} className="text-lg font-semibold">Credit and billing policy</h2>
          <p className="text-sm text-muted-foreground">Policy version {policy.version}. Changes take effect across backend instances after saving.</p>
        </div>
        <Button variant="outline" size="sm" disabled={saving || Boolean(conflict)} onClick={() => void fetchCurrent(false)}>Check current policy</Button>
      </div>
      <fieldset className="min-w-0 space-y-3">
        <legend className="text-base font-semibold">New accounts</legend>
        <div className="grid gap-3 sm:grid-cols-2">
          {control("starter", "Starter grant in microcredits", "1 credit equals 1,000,000 microcredits. Zero grants no credits.")}
          {control("expiry", "Optional starter expiry in days", "Leave blank for no expiry. This applies to new grants only.")}
        </div>
      </fieldset>
      <fieldset className="min-w-0 space-y-3">
        <legend className="text-base font-semibold">Upstream spending</legend>
        {control("global", "Global USD cap", "This cap covers cumulative upstream spending and outstanding reservations. It is separate from user credits. Zero denies spending.", true)}
      </fieldset>
      <ProviderCaps {...{ values, errors, change, saving }} />
      <fieldset className="min-w-0 space-y-3">
        <legend className="text-base font-semibold">Rate limits and retention</legend>
        <p className="text-sm text-muted-foreground">Quotas use fixed UTC minute windows. Use feature flags to disable a feature.</p>
        <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-3">
          {settingsFields.map(({ key, label }) => control(key, label))}
        </div>
      </fieldset>
      {conflict && <Alert className="space-y-2 [overflow-wrap:anywhere]">
        <AlertTitle>Another administrator changed this policy.</AlertTitle>
        <AlertDescription>
          {latest ? `Review version ${latest.version} before saving. Your edits are still here.` : conflict.error ?? "Loading the latest policy…"}
        </AlertDescription>
        {latestValues && <>
          <ul className="space-y-1 text-sm">
            {edited.map((key) => <li key={key}>
              <span className="font-medium">{fieldLabel(key)}</span> · Current: {latestValues[key] || "None"} · Your edit: {values[key] || "None"}
            </li>)}
          </ul>
          <div className="flex flex-wrap gap-2">
            <Button variant="outline" onClick={() => review(false)}>Use latest policy</Button>
            <Button onClick={() => review(true)}>Review my edits</Button>
          </div>
        </>}
        {conflict.error && <Button variant="outline" onClick={() => void fetchCurrent()}>Retry loading policy</Button>}
      </Alert>}
      {notice && <Alert role="status"><AlertDescription>{notice}</AlertDescription></Alert>}
      <Operation reason label="Save runtime settings" disabled={Boolean(conflict) || !edited.length || Object.keys(errors).length > 0}
        description="Apply these settings immediately. Raising caps can authorize additional upstream spending. Lowering caps can block new spending or interrupt ongoing inference, while existing usage is still reconciled."
        run={async (reason) => {
          setSaving(true);
          const settings = Object.fromEntries(settingsFields.map(({ key }) => [key, Number(values[key])]));
          const caps = Object.fromEntries(Object.entries(values)
            .filter(([key, value]) => key.startsWith("provider:") && value !== "")
            .map(([key, value]) => [key.slice(9), value]));
          try {
            const saved = await api.request<Policy>("/admin/settings", { method: "PATCH", body: {
              reason, version: policy.version,
              settings: { ...settings, global_cap_usd: values.global, provider_caps_usd: caps },
              starter: { amount_microcredits: values.starter, expiry_days: values.expiry ? Number(values.expiry) : null },
            } });
            setPolicy(saved);
            setValues(policyValues(saved));
            setNotice(`Policy version ${saved.version} saved.`);
            onSaved();
          } catch (error) {
            if (!(error instanceof ApiError) || error.status !== 409) throw error;
            await fetchCurrent();
          } finally {
            setSaving(false);
          }
        }} />
    </section>
    <section className={panelClass} aria-label="Billing policy audit history">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-base font-semibold">Billing policy audit history</h2>
        <Link href="/admin/audit" className={buttonVariants({ variant: "outline", size: "sm" })}>Open audit log</Link>
      </div>
      <Records<AuditEvent> path="/admin/audit?action=settings.configure" revision={policy.version} rowKey={(event) => event.id}
        columns={["Version", "Actor", "Reason", "Changed providers", "Time"]}
        row={(event) => [event.change.version, event.actor_id, event.reason, event.change.changed_provider_ids?.join(", ") || "—", date(event.created_at)]} />
    </section>
  </>;
}

export function BillingPolicy({ onSaved }: { onSaved: () => void }) {
  return <Data<Policy> path="/admin/settings">{(policy) => <PolicyEditor initial={policy} onSaved={onSaved} />}</Data>;
}
