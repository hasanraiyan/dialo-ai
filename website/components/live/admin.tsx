"use client";

import { useId, useState, type ReactNode } from "react";
import { FormField } from "@/components/patterns/form-field";
import { DisabledState } from "@/components/patterns/state-view";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Checkbox } from "@/components/ui/checkbox";
import { FieldLabel } from "@/components/ui/field";
import { Input } from "@/components/ui/input";
import { Button } from "@/components/ui/button";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { Textarea } from "@/components/ui/textarea";
import { credits, queryString } from "@/lib/live-api";
import { Data, Fields, Heading, RecordTable, Records, date, metrics } from "./data";
import { Operation } from "./operation";
import { Providers, type ManagedProvider } from "./provider-management";
import { useSession } from "./session";
import { TraceDirectory } from "./traces";

interface User {
  id: string; email: string | null; display_name: string | null; role: string; status: string; created_at: string;
}
interface Model {
  id: string; provider_id: string; upstream_id: string; display_name: string;
  capabilities: string[]; limits: Record<string, number | null>; enabled: boolean; published: boolean;
}
interface Pricing {
  id: string; version: number; effective_at: string;
  rates: Record<string, { credits_per_unit: string; provider_cost_usd: string; markup_multiplier: string }>;
}
interface Ledger {
  id: string; kind: string; amount: string; actor_id: string | null; reason: string | null; created_at: string;
}
interface Usage {
  id: string; user_id: string | null; model_id: string; provider_id: string; state: string; capability: string;
  price_id: string; usage: Record<string, number> | null; actual_cost: string | null;
  charged: string | null; overrun: string | null; created_at: string;
}
interface Spend { scope: string; cap_usd: string; spent_usd: string; reserved_usd: string }
interface Audit {
  id: string; actor_id: string; request_id: string; action: string; target: string; reason: string; created_at: string;
}
interface Settings {
  user_requests_per_minute: number; model_requests_per_minute: number; capability_requests_per_minute: number;
  global_cap_usd: string; provider_caps_usd: Record<string, string>; history_retention_days: number;
  trace_retention_days: number; live_session_seconds: number;
}
interface Starter { amount_microcredits_exact: string; expiry_days: number | null }
interface Policy { version: number; settings: Settings; starter: Starter }
interface Flags { version: number; flags: Record<string, boolean> }

const units = ["input_token", "output_token", "audio_input_token", "audio_output_token", "audio_input_second",
  "audio_output_second", "image", "image_input_token", "image_output_token"];
const capabilityLabels: Record<string, string> = {
  chat: "Text chat", chat_streaming: "Streaming chat", chat_tools: "Tool calling", chat_image_input: "Chat image input",
  chat_structured_output: "Structured chat output", live: "Live voice", live_audio_input: "Live audio input",
  live_audio_output: "Live audio output", image: "Image generation", image_edit: "Image editing",
};
const limits = ["max_input_tokens", "max_output_tokens", "max_images", "image_input_token_ceiling", "max_session_seconds"];
const roles = ["user", "admin", "super_admin"];
const segment = encodeURIComponent;
const panelClass = "min-w-0 space-y-4 rounded-lg border border-border bg-card p-4 sm:p-5";

function label(name: string) { return name.replaceAll("_", " "); }

function integer(value: string, minimum: number) {
  if (!/^-?\d+$/.test(value) || !Number.isSafeInteger(Number(value)) || Number(value) < minimum) {
    throw new TypeError(`Enter a whole number of at least ${minimum}.`);
  }
  return Number(value);
}

function exactMicrocredits(value: string, allowDeduction: boolean) {
  const minimum = allowDeduction ? -BigInt("9000000000000000000") : BigInt(0);
  const maximum = BigInt("9000000000000000000");
  if (!/^-?\d{1,19}$/.test(value) || BigInt(value) < minimum || BigInt(value) > maximum) {
    throw new TypeError("Enter a whole microcredit amount within the permitted range.");
  }
  return BigInt(value).toString();
}

function text(value: string) {
  if (!value.trim()) throw new TypeError("Complete the required fields.");
  return value.trim();
}

function decimal(value: string) {
  if (!/^\d+(?:\.\d+)?$/.test(value)) throw new TypeError("Enter a non-negative decimal.");
  return value;
}

function Search({ fields, submit }: { fields: string[]; submit: (values: Record<string, string>) => void }) {
  const id = useId();
  return <form className="grid items-end gap-3 rounded-lg border border-border bg-card p-4 sm:grid-cols-3" onSubmit={(event) => {
    event.preventDefault();
    submit(Object.fromEntries([...new FormData(event.currentTarget)].map(([key, value]) => [key, String(value).trim()])));
  }}>{fields.map((key) => <FormField key={key} id={`${id}-${key}`} label={key === "q" ? "Search accounts" : label(key)} className="min-w-0 capitalize">
    {(props) => <Input {...props} name={key} />}
  </FormField>)}<Button type="submit" className="sm:justify-self-start">Filter</Button></form>;
}

function EditorField({ name, value, change, choices, type }: {
  name: string; value: string; change: (value: string) => void; choices?: string[]; type?: string;
}) {
  const id = useId();
  return <FormField id={id} label={label(name)} className="min-w-0 capitalize">
    {(props) => choices ? <NativeSelect {...props} className="w-full" value={value} onChange={(event) => change(event.target.value)}>
      {choices.map((choice) => <NativeSelectOption key={choice}>{choice}</NativeSelectOption>)}
    </NativeSelect> : <Input {...props} value={value} type={type ?? "text"} onChange={(event) => change(event.target.value)} />}
  </FormField>;
}

function EditFields({ values, change, choices = {}, types = {} }: {
  values: Record<string, string>; change: (key: string, value: string) => void;
  choices?: Record<string, string[]>; types?: Record<string, string>;
}) {
  return <div className="grid gap-3 sm:grid-cols-2">
    {Object.entries(values).map(([key, value]) => <EditorField key={key} name={key} value={value}
      change={(next) => change(key, next)} choices={choices[key]} type={types[key]} />)}
  </div>;
}

function mutationNotice(reload: () => void, setNotice: (value: string) => void) {
  reload();
  setNotice("Change recorded.");
}

function Users({ revision, reload }: { revision: number; reload: () => void }) {
  const { api, profile } = useSession();
  const [filters, setFilters] = useState("");
  const [selected, setSelected] = useState<User>();
  return <>
    <Search fields={["q", "status"]} submit={(values) => { setFilters(queryString(values)); setSelected(undefined); }} />
    <Records<User> path={"/admin/users" + filters} revision={revision} rowKey={(user) => user.id}
      columns={["Account", "ID", "Role", "Status", "Created", "Actions"]}
      row={(user) => [user.display_name || user.email, user.id, user.role, user.status, date(user.created_at),
        <Button key="action" variant="outline" onClick={() => setSelected(user)}>Manage</Button>]} />
    {selected && <UserActions key={selected.id + revision} user={selected}
      close={() => { setSelected(undefined); reload(); }}
      change={async (action, body) => { await api.request("/admin/users/" + segment(selected.id) + "/" + action, { method: "PATCH", body }); }}
      allowed={selected.id !== profile.id && selected.status !== "deleted" && (profile.role === "super_admin" || selected.role === "user")}
      canChangeRole={profile.role === "super_admin"} />}
  </>;
}

function UserActions({ user, close, change, allowed, canChangeRole }: {
  user: User; close: () => void; change: (action: string, body: unknown) => Promise<void>; allowed: boolean; canChangeRole: boolean;
}) {
  const [role, setRole] = useState(user.role);
  return <section className={panelClass}>
    <Fields values={{ Account: user.display_name, Email: user.email, ID: user.id, Status: user.status, Role: user.role }} />
    {allowed && <Operation reason label={user.status === "suspended" ? "Reactivate account" : "Suspend account"}
      description="Update the account’s access. Suspension revokes all of its device sessions."
      run={async (reason) => { await change("status", { reason, suspended: user.status !== "suspended" }); close(); }} />}
    {allowed && canChangeRole && <Operation reason label="Change role" submitDisabled={role === user.role}
      description={`Assign the ${role} role to this account.`}
      run={async (reason) => { await change("role", { reason, role }); close(); }}>
      <EditorField name="Role" value={role} change={setRole} choices={roles} />
    </Operation>}
  </section>;
}

function Models({ revision, reload }: { revision: number; reload: () => void }) {
  const [selected, setSelected] = useState<string | null>();
  const [pricing, setPricing] = useState(false);
  const select = (id: string | null | undefined) => { setSelected(id); setPricing(false); };
  return <>
    <Button onClick={() => select(null)}>Add model</Button>
    <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => {
      event.preventDefault();
      const id = String(new FormData(event.currentTarget).get("model_id") ?? "").trim();
      if (id) select(id);
    }}>
      <label className="block text-sm">Public model ID<Input name="model_id" maxLength={80} required /></label>
      <Button variant="outline" type="submit">Open model</Button>
    </form>
    {selected === null && <ModelEditor key="new" model={null} close={() => select(undefined)} saved={(id) => { select(id); reload(); }} />}
    <Records<Model> path="/admin/models" revision={revision} rowKey={(item) => item.id}
      columns={["Model", "ID", "Provider", "Capabilities", "Status", "Action"]}
      row={(item) => [item.display_name, item.id, item.provider_id,
        item.capabilities.map((capability) => capabilityLabels[capability] ?? label(capability)).join(", ") || "Unconfigured",
        `${item.enabled ? "Enabled" : "Disabled"} · ${item.published ? "Published" : "Unpublished"}`,
        <Button key="action" variant="outline" onClick={() => select(item.id)}>Configure</Button>]} />
    {selected && <Data<Model> path={"/admin/models/" + segment(selected)} revision={revision}>
      {(model) => <>
        <ModelEditor key={model.id + revision} model={model} close={() => select(undefined)} saved={reload} />
        <Button variant="outline" onClick={() => setPricing((value) => !value)}>{pricing ? "Hide pricing" : "Manage pricing"}</Button>
        {pricing && <PricingEditor key={model.id + revision} model={model.id} revision={revision} reload={reload} />}
        {model.capabilities.includes("chat") && <ModelTest key={model.id} model={model} />}
      </>}
    </Data>}
  </>;
}

function ModelCapabilities({ provider, capabilities, change }: {
  provider: string; capabilities: string[]; change: (value: string[]) => void;
}) {
  if (!/^[a-z0-9][a-z0-9_-]{0,79}$/.test(provider)) return <p className="text-sm text-muted-foreground">Enter a provider ID to configure its supported capabilities.</p>;
  return <Data<ManagedProvider> path={"/admin/providers/" + segment(provider)}>
    {(value) => <fieldset className="grid min-w-0 gap-1 sm:grid-cols-2">
      <legend className="mb-2 font-medium">Capabilities</legend>
      {[...new Set([...value.capabilities, ...capabilities])].map((capability) => <FieldLabel key={capability} className="min-h-10">
        <Checkbox checked={capabilities.includes(capability)} onCheckedChange={(checked) =>
          change(checked ? [...capabilities, capability] : capabilities.filter((item) => item !== capability))} />
        {capabilityLabels[capability] ?? label(capability)}
      </FieldLabel>)}
    </fieldset>}
  </Data>;
}

function ModelEditor({ model, saved, close }: { model: Model | null; saved: (id: string) => void; close: () => void }) {
  const { api } = useSession();
  const [id, setId] = useState(model?.id ?? "");
  const [provider, setProvider] = useState(model?.provider_id ?? "");
  const [upstream, setUpstream] = useState(model?.upstream_id ?? "");
  const [name, setName] = useState(model?.display_name ?? "");
  const [enabled, setEnabled] = useState(model?.enabled ?? false);
  const [published, setPublished] = useState(model?.published ?? false);
  const [caps, setCaps] = useState(model?.capabilities ?? []);
  const [bounds, setBounds] = useState(Object.fromEntries(limits.map((key) => [key, String(model?.limits[key] ?? "")])));
  return <section className={panelClass} aria-label="Model configuration">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 className="font-semibold [overflow-wrap:anywhere]">{model ? model.display_name : "New model"}</h2>
      <Button variant="ghost" onClick={close}>Close model</Button>
    </div>
    {!model && <EditorField name="Model ID" value={id} change={setId} />}
    {model ? <Fields values={{ "Public model ID": model.id, Provider: model.provider_id, "Upstream model ID": model.upstream_id }} /> :
      <div className="grid gap-3 sm:grid-cols-2">
        <EditorField name="Provider ID" value={provider} change={(value) => { setProvider(value); setCaps([]); }} />
        <EditorField name="Upstream model ID" value={upstream} change={setUpstream} />
      </div>}
    <EditorField name="Display name" value={name} change={setName} />
    <ModelCapabilities provider={provider.trim()} capabilities={caps} change={setCaps} />
    <fieldset>
      <legend className="mb-2 font-medium">Request limits</legend>
      <EditFields values={bounds} change={(key, value) => setBounds({ ...bounds, [key]: value })} />
    </fieldset>
    {model && <fieldset className="flex min-w-0 flex-wrap gap-x-4">
      <legend className="mb-2 font-medium">Availability</legend>
      <FieldLabel className="min-h-10"><Checkbox checked={enabled} onCheckedChange={(checked) => {
        setEnabled(checked); if (!checked) setPublished(false);
      }} /> Enable model</FieldLabel>
      <FieldLabel className="min-h-10"><Checkbox checked={published} disabled={!enabled}
        onCheckedChange={setPublished} /> Publish to user catalogue</FieldLabel>
    </fieldset>}
    <p className="text-sm text-muted-foreground">Set capability limits and publish pricing before making the model publicly available.</p>
    <Operation reason label="Save model" description="Apply this model configuration to the managed catalogue."
      run={async (reason) => {
        if (enabled && !caps.length) throw new TypeError("Select at least one capability to enable the model.");
        const identifier = text(id);
        await api.request("/admin/models/" + segment(identifier), { method: "PUT", body: { reason, provider_id: text(provider), config: {
          upstream_id: text(upstream), display_name: text(name), enabled, published, capabilities: caps,
          limits: Object.fromEntries(Object.entries(bounds).map(([key, value]) => [key, value ? integer(value, 1) : null])),
        } } });
        saved(identifier);
      }} />
    {model?.enabled && <Operation reason destructive label="Disable model" description="Disable the model for new managed requests."
      run={async (reason) => {
        await api.request("/admin/models/" + segment(model.id), { method: "DELETE", body: { reason } });
        saved(model.id);
      }} />}
  </section>;
}

function ModelTest({ model }: { model: Model }) {
  const { api } = useSession();
  const [prompt, setPrompt] = useState("");
  const [maximum, setMaximum] = useState(String(Math.min(64, model.limits.max_output_tokens ?? 64)));
  const [result, setResult] = useState<{ status: string; inference_id: string; usage: Record<string, number> | null }>();
  return <section className={panelClass}>
    <h2 className="font-semibold">Test chat inference</h2>
    <p className="text-sm text-muted-foreground">Run one bounded chat request against this model. The request uses configured pricing, credits, and spend limits.</p>
    <Operation reason label="Run test inference" submitDisabled={!prompt.trim()}
      description="Authorize the cost of a chat request using this model and your account’s credits."
      run={async (reason) => {
        const count = integer(maximum, 1);
        if (count > Math.min(128, model.limits.max_output_tokens ?? 128)) throw new TypeError("Use an output limit within the model’s limit and at most 128 tokens.");
        setResult(undefined);
        setResult(await api.request("/admin/models/" + segment(model.id) + "/test", { method: "POST", body: {
          reason, authorize_cost: true, prompt: text(prompt), max_output_tokens: count,
        } }));
        setPrompt("");
      }}>
      <label className="block text-sm">Test prompt<Input value={prompt} maxLength={1000} onChange={(event) => setPrompt(event.target.value)} /></label>
      <EditorField name="Test output token limit" value={maximum} change={setMaximum} />
    </Operation>
    {result && <div role="status"><Fields values={{ Status: result.status, "Inference ID": result.inference_id, Usage: metrics(result.usage) }} /></div>}
  </section>;
}

function PricingPanel({ revision, reload }: { revision: number; reload: () => void }) {
  const [model, setModel] = useState("");
  return <>
    <Search fields={["model_id"]} submit={(values) => setModel(values.model_id)} />
    {model && <PricingEditor key={model + revision} model={model} revision={revision} reload={reload} />}
  </>;
}

function PricingEditor({ model, revision, reload }: { model: string; revision: number; reload: () => void }) {
  const { api } = useSession();
  const [entries, setEntries] = useState<Pricing["rates"]>({});
  const path = "/admin/models/" + segment(model) + "/pricing";
  return <>
    <Records<Pricing> path={path} revision={revision} rowKey={(item) => item.id}
      columns={["Version", "Effective date", "Credit rates", "Provider rates", "Markup"]}
      row={(item) => [item.version, date(item.effective_at),
        metrics(Object.fromEntries(Object.entries(item.rates).map(([unit, rate]) => [unit, rate.credits_per_unit]))),
        metrics(Object.fromEntries(Object.entries(item.rates).map(([unit, rate]) => [unit, rate.provider_cost_usd])), " USD"),
        metrics(Object.fromEntries(Object.entries(item.rates).map(([unit, rate]) => [unit, rate.markup_multiplier])))]} />
    <fieldset className={panelClass}><legend className="px-1 font-medium">New immutable pricing version</legend>
      {units.map((unit) => <div key={unit}>
        <FieldLabel className="min-h-10 capitalize"><Checkbox checked={unit in entries} onCheckedChange={(checked) => {
          const next = { ...entries };
          if (checked) next[unit] = { credits_per_unit: "", provider_cost_usd: "", markup_multiplier: "" };
          else delete next[unit];
          setEntries(next);
        }} /> {label(unit)}</FieldLabel>
        {entries[unit] && <div className="space-y-2" role="group" aria-label={label(unit) + " rates"}>
          <EditFields values={entries[unit]} change={(key, value) => setEntries({ ...entries, [unit]: { ...entries[unit], [key]: value } })} />
        </div>}
      </div>)}
      <Operation reason disabled={!Object.keys(entries).length} label="Publish pricing version"
        description="Publish a new effective pricing version. Existing requests keep their pinned version."
        run={async (reason) => {
          for (const rate of Object.values(entries)) Object.values(rate).forEach(decimal);
          await api.request(path, { method: "POST", body: { reason, pricing: { rates: entries } } });
          reload();
        }} />
    </fieldset>
  </>;
}

function CreditsPanel({ revision, reload }: { revision: number; reload: () => void }) {
  const [owner, setOwner] = useState("");
  return <>
    <Search fields={["user_id"]} submit={(values) => setOwner(values.user_id)} />
    {owner && <LedgerPanel key={owner} owner={owner} revision={revision} reload={reload} />}
  </>;
}

function LedgerPanel({ owner, revision, reload }: { owner: string; revision: number; reload: () => void }) {
  const { api } = useSession();
  const [amount, setAmount] = useState("");
  const [expiry, setExpiry] = useState("");
  const path = "/admin/users/" + segment(owner) + "/credits";
  return <>
    <Records<Ledger> path={path} revision={revision} rowKey={(item) => item.id}
      columns={["Type", "Credits", "Actor", "Reason", "Time"]}
      row={(item) => [item.kind, credits(item.amount), item.actor_id, item.reason, date(item.created_at)]} />
    <EditorField name="Signed amount in microcredits" value={amount} change={setAmount} />
    <EditorField name="Optional expiry for a grant" value={expiry} change={setExpiry} type="datetime-local" />
    <Operation reason destructive={amount.startsWith("-")} label="Adjust credits"
      description={`Apply ${amount || "the entered"} microcredits to account ${owner}. Negative amounts deduct credits.`}
      run={async (reason) => {
        const amount_microcredits = exactMicrocredits(amount, true);
        if (amount_microcredits === "0") throw new TypeError("Enter a nonzero amount.");
        await api.request(path, { method: "POST", body: { amount_microcredits, reason, expires_at: expiry ? new Date(expiry).toISOString() : null } });
        setAmount("");
        setExpiry("");
        reload();
      }} />
  </>;
}

function SpendTable({ revision }: { revision: number }) {
  return <Records<Spend> path="/admin/spend" revision={revision} rowKey={(item) => item.scope}
    columns={["Scope", "Cap (USD)", "Spent (USD)", "Reserved (USD)"]}
    row={(item) => [item.scope, item.cap_usd, item.spent_usd, item.reserved_usd]} />;
}

function AdminUsage({ revision, reload }: { revision: number; reload: () => void }) {
  const [filters, setFilters] = useState("");
  const [request, setRequest] = useState<Usage>();
  return <>
    <SpendTable revision={revision} />
    <Search fields={["request_id", "user_id", "provider_id", "model_id", "status"]}
      submit={(values) => { setFilters(queryString(values)); setRequest(undefined); }} />
    <Records<Usage> path={"/admin/usage" + filters} revision={revision} rowKey={(item) => item.id}
      columns={["Request", "Account", "Model / provider", "State", "Verified usage", "Provider cost (USD)", "Charged credits", "Time", "Action"]}
      row={(item) => [item.id, item.user_id, `${item.model_id} / ${item.provider_id}`, item.state, metrics(item.usage),
        item.actual_cost ?? "Unavailable", item.charged === null ? "Unavailable" : credits(item.charged), date(item.created_at),
        <Button key="reconcile" variant="outline" disabled={!item.user_id} onClick={() => setRequest(item)}>Reconcile</Button>]} />
    {request && <Reconcile key={request.id} request={request} saved={() => { setRequest(undefined); reload(); }} />}
  </>;
}

function Reconcile({ request, saved }: { request: Usage; saved: () => void }) {
  const { api } = useSession();
  const [values, setValues] = useState(Object.fromEntries(units.map((unit) => [unit, String(request.usage?.[unit] ?? "")])));
  return <section className={panelClass}>
    <Fields values={{ Request: request.id, Capability: request.capability, "Pinned price": request.price_id, "Overrun (USD)": request.overrun }} />
    <EditFields values={values} change={(key, value) => setValues({ ...values, [key]: value })} />
    <Operation reason label="Reconcile usage" description="Submit the complete verified cumulative usage for this request using its pinned pricing."
      run={async (reason) => {
        const usage = Object.fromEntries(Object.entries(values).filter(([, value]) => value).map(([key, value]) => [key, integer(value, 0)]));
        if (!Object.keys(usage).length) throw new TypeError("Enter the verified usage units.");
        await api.request("/admin/usage/" + segment(request.id) + "/reconcile", { method: "POST", body: { reason, usage } });
        saved();
      }} />
  </section>;
}

function SettingsPanel({ revision, reload }: { revision: number; reload: () => void }) {
  const { profile } = useSession();
  if (profile.role !== "super_admin") return <DisabledState title="Settings and feature flags" reason="Settings and feature flags require Super Admin access." />;
  return <>
    <Data<Policy> path="/admin/settings" revision={revision}>{(policy) =>
      <PolicyEditor key={policy.version + ":" + revision} policy={policy} reload={reload} />}</Data>
    <Data<Flags> path="/admin/flags" revision={revision}>{(data) =>
      <FlagEditor key={data.version + ":" + revision} data={data} reload={reload} />}</Data>
    <Button variant="outline" onClick={reload}>Reload current settings and flags</Button>
  </>;
}

function PolicyEditor({ policy, reload }: { policy: Policy; reload: () => void }) {
  const { api } = useSession();
  const capsId = useId();
  const { provider_caps_usd, ...initial } = policy.settings;
  const [values, setValues] = useState(Object.fromEntries(Object.entries(initial).map(([key, value]) => [key, String(value)])));
  const [caps, setCaps] = useState(Object.entries(provider_caps_usd).map(([key, value]) => key + "=" + value).join("\n"));
  const [starter, setStarter] = useState(policy.starter.amount_microcredits_exact);
  const [expiry, setExpiry] = useState(String(policy.starter.expiry_days ?? ""));
  return <section className={panelClass}>
    <h2 className="font-semibold">Runtime settings</h2>
    <EditFields values={values} change={(key, value) => setValues({ ...values, [key]: value })} />
    <FormField id={capsId} label="Provider caps in USD, one provider=value per line">
      {(props) => <Textarea {...props} value={caps} onChange={(event) => setCaps(event.target.value)} />}
    </FormField>
    <EditorField name="Starter grant in microcredits" value={starter} change={setStarter} />
    <EditorField name="Optional starter expiry in days" value={expiry} change={setExpiry} />
    <Operation reason label="Save runtime settings" description="Replace the reviewed runtime policy and starter grant settings."
      run={async (reason) => {
        const settings = Object.fromEntries(Object.entries(values).map(([key, value]) =>
          [key, key === "global_cap_usd" ? decimal(value) : integer(value, 1)]));
        const capsByProvider = Object.fromEntries(caps.split("\n").map((line) => line.trim()).filter(Boolean).map((line) => {
          const parts = line.split("=");
          if (parts.length !== 2) throw new TypeError("Enter provider caps as provider=value.");
          return [text(parts[0]), decimal(parts[1].trim())];
        }));
        await api.request("/admin/settings", { method: "PATCH", body: {
          reason, version: policy.version, settings: { ...settings, provider_caps_usd: capsByProvider },
          starter: { amount_microcredits: exactMicrocredits(starter, false), expiry_days: expiry ? integer(expiry, 1) : null },
        } });
        reload();
      }} />
  </section>;
}

function FlagEditor({ data, reload }: { data: Flags; reload: () => void }) {
  const { api } = useSession();
  const [flags, setFlags] = useState(data.flags);
  return <section className={panelClass}>
    <h2 className="font-semibold">Feature flags</h2>
    <div className="flex flex-wrap gap-x-4">{Object.entries(flags).map(([key, enabled]) => <FieldLabel key={key} className="min-h-10 capitalize">
      <Checkbox checked={enabled} onCheckedChange={(checked) => setFlags({ ...flags, [key]: checked })} /> {key}
    </FieldLabel>)}</div>
    <Operation reason label="Save feature flags" description="Apply these flags to managed Cloud features."
      run={async (reason) => {
        await api.request("/admin/flags", { method: "PUT", body: { reason, version: data.version, flags } });
        reload();
      }} />
  </section>;
}

function AuditLog({ revision }: { revision: number }) {
  const [filters, setFilters] = useState("");
  return <>
    <Search fields={["actor_id"]} submit={(values) => setFilters(queryString(values))} />
    <Records<Audit> path={"/admin/audit" + filters} revision={revision} rowKey={(item) => item.id}
      columns={["Action", "Actor", "Target", "Reason", "Request ID", "Time"]}
      row={(item) => [item.action, item.actor_id, item.target, item.reason, item.request_id, date(item.created_at)]} />
  </>;
}

function Overview({ revision }: { revision: number }) {
  return <>
    <Data<{ users_by_status: Record<string, number>; requests_by_state: Record<string, number>;
      provider_cost_usd: string; available_microcredits: string; reserved_microcredits: string;
      credit_net_24h_microcredits: string; database_ready: boolean }> path="/admin/overview" revision={revision}>
      {(data) => <Fields values={{
        "Account counts": Object.entries(data.users_by_status).map(([key, count]) => `${count} ${key}`).join(", "),
        "Request counts": Object.entries(data.requests_by_state).map(([key, count]) => `${count} ${key}`).join(", "),
        "Provider spend": data.provider_cost_usd + " USD", "Available credits": credits(data.available_microcredits),
        "Reserved credits": credits(data.reserved_microcredits), "Net credits in 24 hours": credits(data.credit_net_24h_microcredits),
        Database: data.database_ready ? "Ready" : "Unavailable",
      }} />}
    </Data>
    <SpendTable revision={revision} />
    <h2 className="font-semibold">Recent audit events</h2>
    <Data<Audit[]> path="/admin/audit?limit=5" revision={revision}>{(items) => <RecordTable items={items} rowKey={(item) => item.id}
      columns={["Action", "Actor", "Reason", "Time"]} row={(item) => [item.action, item.actor_id, item.reason, date(item.created_at)]} />}</Data>
  </>;
}

export function LiveAdmin({ section }: { section: string }) {
  const [revision, setRevision] = useState(0);
  const [notice, setNotice] = useState("");
  const refresh = () => setRevision((current) => current + 1);
  const reload = () => mutationNotice(refresh, setNotice);
  if (section === "traces") return <TraceDirectory admin />;
  const sections: Record<string, { title: string; content: ReactNode }> = {
    overview: { title: "Operations overview", content: <Overview revision={revision} /> },
    users: { title: "Accounts", content: <Users {...{ revision, reload }} /> },
    providers: { title: "Providers", content: <Providers {...{ revision, reload }} /> },
    models: { title: "Model catalogue", content: <Models {...{ revision, reload }} /> },
    pricing: { title: "Versioned model pricing", content: <PricingPanel {...{ revision, reload }} /> },
    credits: { title: "Credits and reconciliation", content: <CreditsPanel {...{ revision, reload }} /> },
    usage: { title: "Usage and spend", content: <AdminUsage {...{ revision, reload }} /> },
    settings: { title: "Settings and flags", content: <SettingsPanel revision={revision} reload={refresh} /> },
    audit: { title: "Audit log", content: <AuditLog revision={revision} /> },
  };
  const { title, content } = sections[section] ?? sections.overview;
  return <section className="space-y-4"><Heading title={title} />
    {notice && <Alert role="status"><AlertDescription>{notice}</AlertDescription></Alert>}
    {content}
  </section>;
}
