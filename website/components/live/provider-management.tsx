"use client";

import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { apiMessage } from "@/lib/live-api";
import { Data, Fields, Records, date } from "./data";
import { Operation } from "./operation";
import { useSession } from "./session";

const protocols = {
  openai: "OpenAI Native",
  "openai-compatible": "OpenAI-compatible",
  gemini: "Gemini Native",
};

type Protocol = keyof typeof protocols;

export interface ManagedProvider {
  id: string;
  adapter: Protocol;
  display_name: string;
  enabled: boolean;
  base_url: string | null;
  live_url: string | null;
  capabilities: string[];
  credential_status: "ready" | "missing";
}

interface Credential {
  id: string;
  label: string;
  priority: number;
  enabled: boolean;
  revoked: boolean;
  masked: string;
  requests_per_minute?: number | null;
  cooldown_until: string | null;
  cleanup_pending?: boolean;
}

interface DiscoveredModel { upstream_id: string; display_name: string }
interface DiscoveryPage { models: DiscoveredModel[]; next_cursor: string | null }
interface ImportModel extends DiscoveredModel { id: string }

const selectClass = "h-8 w-full border border-input bg-background px-2.5 text-xs";
const sectionClass = "min-w-0 space-y-4 rounded-lg border p-4 sm:p-5";
const providerIdPattern = /^[a-z0-9][a-z0-9_-]{0,79}$/;
const importLimit = 25;

function providerPath(id: string) {
  return "/admin/providers/" + encodeURIComponent(id);
}

function endpoint(value: string, scheme: "https:" | "wss:") {
  const name = scheme === "https:" ? "HTTPS API base URL" : "Live WebSocket URL";
  const url = URL.parse(value.trim());
  if (!url || url.protocol !== scheme || url.username || url.password || url.port || url.search || url.hash) {
    throw new TypeError(`Enter a ${name} without credentials, a custom port, a query, or a fragment.`);
  }
  return value.trim();
}

function required(value: string, name: string) {
  if (!value.trim()) throw new TypeError(`Enter ${name}.`);
  return value.trim();
}

function credentialNumber(value: string, minimum: number, maximum: number, label: string) {
  if (!/^\d{1,6}$/.test(value) || Number(value) < minimum || Number(value) > maximum) {
    throw new TypeError(`Enter a whole number from ${minimum} through ${maximum.toLocaleString()} for ${label}.`);
  }
  return Number(value);
}

function status(provider: ManagedProvider) {
  return provider.enabled ? "Enabled" : "Disabled";
}

function keyStatus(provider: ManagedProvider) {
  return provider.credential_status === "ready" ? "Ready" : "No eligible key";
}

export function Providers({ revision, reload }: { revision: number; reload: () => void }) {
  const { profile } = useSession();
  const [selected, setSelected] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const canEdit = profile.role === "super_admin";
  return <>
    {canEdit ? <Button variant="outline" onClick={() => { setCreating(true); setSelected(null); }}>Add provider</Button> :
      <p className="text-sm text-muted-foreground">Provider configuration and credentials require Super Admin access.</p>}
    {creating && <ProviderEditor saved={(id) => { setCreating(false); setSelected(id); reload(); }}
      cancel={() => setCreating(false)} />}
    <Records<ManagedProvider> path="/admin/providers" revision={revision} rowKey={(item) => item.id}
      columns={["Provider", "Protocol", "Status", "Credentials", "Action"]}
      row={(item) => [<div key="provider"><strong>{item.display_name}</strong><div className="text-muted-foreground">{item.id}</div></div>,
        protocols[item.adapter], status(item), keyStatus(item),
        <Button key="open" variant="outline" aria-expanded={selected === item.id}
          onClick={() => { setSelected(item.id); setCreating(false); }}>Open provider</Button>]} />
    {selected && <Data<ManagedProvider> path={providerPath(selected)} revision={revision}>
      {(provider) => <ProviderDetail key={provider.id} provider={provider} canEdit={canEdit} reload={reload}
        close={() => setSelected(null)} />}
    </Data>}
  </>;
}

function ProviderDetail({ provider, canEdit, close, reload }: {
  provider: ManagedProvider; canEdit: boolean; close: () => void; reload: () => void;
}) {
  const { api } = useSession();
  const [editing, setEditing] = useState(false);
  const path = providerPath(provider.id);
  return <div className="space-y-4">
    <section className={sectionClass} aria-label="Provider details">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-lg font-semibold">{provider.display_name}</h3>
        <Button variant="ghost" onClick={close}>Close details</Button>
      </div>
      <Fields values={{
        "Provider ID": provider.id,
        Protocol: protocols[provider.adapter],
        Status: status(provider),
        Credentials: keyStatus(provider),
        "API base URL": provider.base_url,
        ...(provider.adapter === "gemini" ? { "Live WebSocket URL": provider.live_url } : {}),
        "Protocol capabilities": provider.capabilities.map((capability) => capability.replaceAll("_", " ")).join(", ") || "Unavailable",
      }} />
      {canEdit && <div className="flex flex-wrap items-start gap-3">
        <Button variant="outline" onClick={() => setEditing((value) => !value)}>{editing ? "Close configuration" : "Configure provider"}</Button>
        <Operation reason destructive={provider.enabled} label={provider.enabled ? "Disable provider" : "Enable provider"}
          disabled={!provider.enabled && (!provider.base_url || provider.credential_status !== "ready")}
          description={provider.enabled ? "Block new inference requests for all models from this provider." : "Allow this provider to serve eligible published models within its configured spend cap."}
          run={async (reason) => {
            const { adapter, display_name, base_url, live_url } = provider;
            await api.request(path, { method: "PUT", body: { reason, config: { adapter, display_name, base_url, live_url, enabled: !provider.enabled } } });
            reload();
          }} />
      </div>}
      {editing && canEdit && <ProviderEditor provider={provider} saved={() => { setEditing(false); reload(); }}
        cancel={() => setEditing(false)} />}
    </section>
    {canEdit && <Credentials provider={provider.id} reload={reload} />}
    <Discovery provider={provider} />
  </div>;
}

function ProviderEditor({ provider, saved, cancel }: {
  provider?: ManagedProvider; saved: (id: string) => void; cancel: () => void;
}) {
  const { api } = useSession();
  const [id, setId] = useState(provider?.id ?? "");
  const [adapter, setAdapter] = useState<Protocol>(provider?.adapter ?? "openai-compatible");
  const [name, setName] = useState(provider?.display_name ?? "");
  const [base, setBase] = useState(provider?.base_url ?? "");
  const [live, setLive] = useState(provider?.live_url ?? "");

  return <section className={sectionClass}>
    <h3 className="font-semibold">{provider ? "Provider configuration" : "New provider"}</h3>
    <div className="grid gap-3 sm:grid-cols-2">
      {!provider && <label className="text-sm">Provider ID<Input value={id} maxLength={80} onChange={(event) => setId(event.target.value)} /></label>}
      <label className="text-sm">Display name<Input value={name} maxLength={100} onChange={(event) => setName(event.target.value)} /></label>
      {!provider && <label className="text-sm">Protocol<select className={selectClass} value={adapter}
        onChange={(event) => setAdapter(event.target.value as Protocol)}>
        {Object.entries(protocols).map(([value, description]) => <option key={value} value={value}>{description}</option>)}
      </select></label>}
      <label className="text-sm">HTTPS API base URL<Input type="url" value={base} maxLength={512} placeholder="https://provider.example/v1"
        spellCheck={false} onChange={(event) => setBase(event.target.value)} /></label>
      {adapter === "gemini" && <label className="text-sm sm:col-span-2">Live WebSocket URL (optional)<Input type="url" value={live}
        maxLength={512} spellCheck={false} placeholder="wss://provider.example/ws/..." onChange={(event) => setLive(event.target.value)} /></label>}
    </div>
    <p className="text-sm text-muted-foreground">{provider ? "Revoke existing credentials before changing an endpoint." :
      "New providers start disabled. Add credentials and verify the connection before enabling inference."}</p>
    <div className="flex flex-wrap items-start gap-3">
      <Operation reason label="Save provider" description="Apply the endpoint configuration to new requests for this provider."
        run={async (reason) => {
          const identifier = id.trim();
          if (!providerIdPattern.test(identifier)) throw new TypeError("Use a stable provider ID with lowercase letters, numbers, hyphens, or underscores.");
          await api.request(providerPath(identifier), { method: "PUT", body: { reason, config: {
            adapter, display_name: required(name, "a display name"), enabled: provider?.enabled ?? false,
            base_url: endpoint(base, "https:"), live_url: adapter === "gemini" && live.trim() ? endpoint(live, "wss:") : null,
          } } });
          saved(identifier);
        }} />
      <Button variant="ghost" onClick={cancel}>Close form</Button>
    </div>
  </section>;
}

function Credentials({ provider, reload }: { provider: string; reload: () => void }) {
  const { api } = useSession();
  const [page, setPage] = useState(0);
  const pageSize = 25;
  const path = providerPath(provider) + "/credentials";
  return <section className={sectionClass} aria-label="Provider credentials">
    <h3 className="font-semibold">Credentials</h3>
    <CredentialEditor path={path} reload={reload} />
    <Data<Credential[]> path={`${path}?limit=${pageSize}&offset=${page * pageSize}`}>
      {(credentials) => <>
        {credentials.length ? <ul className="divide-y border-y">
          {credentials.map((credential) => {
            const target = path + "/" + encodeURIComponent(credential.id);
            return <li key={credential.id} className="space-y-3 py-3">
              <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
                <div className="min-w-0">
                  <strong className="break-words">{credential.label}</strong>
                  <p className="break-words text-sm text-muted-foreground">{credential.masked} · Priority {credential.priority}
                    {credential.requests_per_minute ? ` · ${credential.requests_per_minute} requests/min` : ""}</p>
                </div>
                <p className="text-sm">{credential.revoked ? "Revoked" : credential.enabled ? "Active" : "Disabled"}
                  {credential.cooldown_until && ` · Cooldown until ${date(credential.cooldown_until)}`}</p>
              </div>
              {credential.cleanup_pending && <p className="text-sm text-muted-foreground">Secret storage cleanup is pending.</p>}
              {credential.revoked ? credential.cleanup_pending && <Operation reason label="Retry secret cleanup"
                description="Retry removing this revoked key from secret storage."
                run={async (reason) => { await api.request(target, { method: "DELETE", body: { reason } }); reload(); }} /> :
                <CredentialEditor path={target} credential={credential} reload={reload} />}
            </li>;
          })}
        </ul> : <p className="text-sm text-muted-foreground">{page ? "No more credentials." : "No credentials have been added."}</p>}
        {(page > 0 || credentials.length === pageSize) && <div className="flex flex-wrap gap-2">
          <Button variant="outline" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous credentials</Button>
          <Button variant="outline" disabled={credentials.length < pageSize} onClick={() => setPage(page + 1)}>Next credentials</Button>
        </div>}
      </>}
    </Data>
  </section>;
}

function CredentialEditor({ path, credential, reload }: { path: string; credential?: Credential; reload: () => void }) {
  const { api } = useSession();
  const [name, setName] = useState(credential?.label ?? "");
  const [order, setOrder] = useState(String(credential?.priority ?? 100));
  const [limit, setLimit] = useState(String(credential?.requests_per_minute ?? ""));
  const [enabled, setEnabled] = useState(true);
  const password = useRef<HTMLInputElement>(null);
  const fields = <div className="grid gap-3 sm:grid-cols-2">
    <label className="text-sm">Credential label<Input value={name} maxLength={100} onChange={(event) => setName(event.target.value)} /></label>
    <label className="text-sm">Priority (lower is preferred)<Input inputMode="numeric" value={order} onChange={(event) => setOrder(event.target.value)} /></label>
    <label className="text-sm">Requests per minute (optional)<Input inputMode="numeric" value={limit} onChange={(event) => setLimit(event.target.value)} /></label>
  </div>;
  const keyField = <label className="block text-sm">Provider API key<Input ref={password} type="password" autoComplete="new-password"
    maxLength={4096} autoCapitalize="none" spellCheck={false} /></label>;
  const submitKey = async (target: string, body: Record<string, unknown>) => {
    const input = password.current;
    if (!input || !/^[!-~]{8,4096}$/.test(input.value)) throw new TypeError("Enter a provider API key of at least eight characters without spaces or line breaks.");
    await api.request(target, { method: "POST", body: { ...body, key: input.value } });
    input.value = "";
    reload();
  };
  const metadata = () => ({
    label: required(name, "a credential label"),
    priority: credentialNumber(order, 0, 1000, "priority"),
    requests_per_minute: limit ? credentialNumber(limit, 1, 100_000, "requests per minute") : null,
  });
  if (!credential) return <Operation reason label="Add credential" description="Store this key securely for the selected provider."
    run={(reason) => submitKey(path, { reason, enabled, ...metadata() })}>
    {fields}
    {keyField}
    <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={enabled} onChange={(event) => setEnabled(event.target.checked)} /> Activate immediately</label>
  </Operation>;

  return <div className="flex flex-wrap items-start gap-3">
    <Operation reason label="Edit credential" description="Update this key’s label and selection priority."
      run={async (reason) => { await api.request(path, { method: "PATCH", body: { reason, ...metadata() } }); reload(); }}>
      {fields}
    </Operation>
    <Operation reason label={credential.enabled ? "Disable credential" : "Activate credential"}
      description="Change whether new requests may select this key."
      run={async (reason) => { await api.request(path, { method: "PATCH", body: { reason, enabled: !credential.enabled } }); reload(); }} />
    <Operation reason label="Rotate credential" description="Replace this key with a new credential value for future requests."
      run={(reason) => submitKey(path + "/rotate", { reason })}>{keyField}</Operation>
    <Operation reason destructive label="Revoke credential" description="Permanently revoke this key for this provider."
      run={async (reason) => { await api.request(path, { method: "DELETE", body: { reason } }); reload(); }} />
  </div>;
}

function Discovery({ provider }: { provider: ManagedProvider }) {
  const { api } = useSession();
  const [page, setPage] = useState<DiscoveryPage>();
  const [selection, setSelection] = useState<ImportModel[]>([]);
  const [probe, setProbe] = useState("");
  const [notice, setNotice] = useState("");
  const [failure, setFailure] = useState("");
  const [busy, setBusy] = useState(false);
  const pending = useRef<AbortController | null>(null);
  const path = providerPath(provider.id);
  const ready = !!provider.base_url && provider.credential_status === "ready";
  useEffect(() => () => pending.current?.abort(), []);

  async function run(task: (signal: AbortSignal) => Promise<void>) {
    if (pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setFailure("");
    setBusy(true);
    try { await task(controller.signal); }
    catch (error) { if (!controller.signal.aborted) setFailure(apiMessage(error)); }
    finally { pending.current = null; if (!controller.signal.aborted) setBusy(false); }
  }

  function fetchModels(cursor?: string) {
    return run(async (signal) => {
      const result = await api.request<DiscoveryPage>(path + "/discover", {
        method: "POST", signal, body: { cursor, limit: importLimit },
      });
      if (!signal.aborted) {
        setPage(result);
        setNotice("");
        if (!cursor) setSelection([]);
      }
    });
  }

  function choose(model: DiscoveredModel, checked: boolean) {
    setSelection((previous) => {
      if (!checked) return previous.filter((item) => item.upstream_id !== model.upstream_id);
      const id = (provider.id + "-" + model.upstream_id.toLowerCase().replace(/[^a-z0-9_-]+/g, "-")).slice(0, 80);
      return previous.length >= importLimit ? previous : [...previous, { ...model, id }];
    });
  }

  return <section className={sectionClass} aria-label="Connection and model discovery">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h3 className="font-semibold">Connection and model discovery</h3>
      <div className="flex flex-wrap gap-2">
        <Button variant="outline" disabled={!ready || busy} onClick={() => void run(async (signal) => {
          setProbe("");
          const result = await api.request<{ status: string; count: number }>(path + "/test-connection", { method: "POST", signal });
          if (!signal.aborted) setProbe(result.status === "ok" ? `Connection verified. ${result.count} models returned.` : "The provider could not be verified.");
        })}>Test connection</Button>
        <Button variant="outline" disabled={!ready || busy} onClick={() => void fetchModels()}>Fetch models</Button>
      </div>
    </div>
    {!ready && <p className="text-sm text-muted-foreground">Configure an endpoint and activate a credential to connect.</p>}
    {busy && <p role="status">Contacting provider…</p>}
    {probe && <p role="status">{probe}</p>}
    {failure && <p role="alert">{failure}</p>}
    {notice && <p role="status">{notice} <Link className="underline" href="/admin/models">Open model catalogue</Link></p>}
    {page && <>
      {page.models.length ? <fieldset className="space-y-2">
        <legend className="text-sm font-medium">Models returned by the provider</legend>
        <ul className="divide-y border-y">
          {page.models.map((model) => {
            const checked = selection.some((item) => item.upstream_id === model.upstream_id);
            return <li key={model.upstream_id} className="py-2"><label className="flex items-start gap-3 text-sm">
              <input className="mt-1" type="checkbox" checked={checked} disabled={busy || (!checked && selection.length >= importLimit)}
                onChange={(event) => choose(model, event.target.checked)} />
              <span className="min-w-0 break-words">{model.display_name}<small className="block text-muted-foreground">{model.upstream_id}</small></span>
            </label></li>;
          })}
        </ul>
      </fieldset> : <p className="text-sm text-muted-foreground">This page returned no models. You can add a model manually in the model catalogue.</p>}
      {page.next_cursor && <Button variant="outline" disabled={!ready || busy} onClick={() => void fetchModels(page.next_cursor ?? undefined)}>Next models</Button>}
      {!!selection.length && <Operation reason label={`Import selected (${selection.length})`} disabled={busy}
        description="Import these models as unpublished drafts. Configure capabilities, limits, and pricing in the model catalogue."
        run={async (reason) => {
          const ids = selection.map((item) => item.id.trim());
          if (ids.some((id) => !providerIdPattern.test(id)) || new Set(ids).size !== ids.length) {
            throw new TypeError("Enter a distinct public model ID for each selected model using lowercase letters, numbers, hyphens, or underscores.");
          }
          const imported = await api.request<{ id: string }[]>(path + "/import", {
            method: "POST", body: { reason, models: selection.map((item, index) => ({ ...item, id: ids[index] })) },
          });
          setSelection([]);
          setNotice(imported.length ? `Imported ${imported.map(({ id }) => id).join(", ")}.` : "The selected models already exist.");
        }}>
        {selection.map((item) => <label key={item.upstream_id} className="block break-words text-sm">Public model ID for {item.upstream_id}
          <Input value={item.id} maxLength={80} onChange={(event) => {
            const id = event.target.value;
            setSelection((previous) => previous.map((model) => model.upstream_id === item.upstream_id ? { ...model, id } : model));
          }} />
        </label>)}
      </Operation>}
    </>}
  </section>;
}
