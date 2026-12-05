"use client";

import { useId, useState, type ReactNode } from "react";
import { FormField } from "@/components/patterns/form-field";
import { DisabledState } from "@/components/patterns/state-view";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Checkbox } from "@/components/ui/checkbox";
import { FieldLabel } from "@/components/ui/field";
import { Input } from "@/components/ui/input";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { credits, queryString } from "@/lib/live-api";
import { BillingPolicy } from "./billing-policy";
import { Data, Fields, Heading, RecordTable, Records, date, metrics } from "./data";
import { Operation } from "./operation";
import { useSession } from "./session";
import { TraceDirectory } from "./traces";

interface User {
  id: string; email: string | null; display_name: string | null; role: string; status: string; created_at: string;
}
export interface RoleModelView {
  id: string;
  role: string;
  provider_id: string;
  display_name: string;
  model_name: string;
  provider_type: "gemini" | "openai" | "openai-compatible";
  capabilities: string[];
  base_url: string | null;
  configured: boolean;
  api_key_configured: boolean;
  env_base_url: string;
  env_api_key: string;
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
interface Flags { version: number; flags: Record<string, boolean> }

const units = ["input_token", "output_token", "audio_input_token", "audio_output_token", "audio_input_second",
  "audio_output_second", "image", "image_input_token", "image_output_token"];
const capabilityLabels: Record<string, string> = {
  chat: "Text chat", chat_streaming: "Streaming chat", chat_tools: "Tool calling", chat_image_input: "Chat image input",
  chat_structured_output: "Structured chat output", live: "Live voice", live_audio_input: "Live audio input",
  live_audio_output: "Live audio output", image: "Image generation", image_edit: "Image editing",
};
const providerTypeLabels: Record<RoleModelView["provider_type"], string> = {
  gemini: "Gemini",
  openai: "OpenAI",
  "openai-compatible": "OpenAI-compatible",
};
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

function Models({ revision }: { revision: number }) {
  const [selected, setSelected] = useState<string>();
  return <>
    <p className="text-sm text-muted-foreground">
      Dialo uses 4 hardcoded model roles (Voice, LLM via{" "}
      <a href="https://superlinked.com/serverless" target="_blank" rel="noreferrer" className="underline underline-offset-4">
        Superlinked Serverless
      </a>
      , Image Generation, and Image Edit). Endpoints and API keys are configured via backend environment variables.
    </p>
    <Data<RoleModelView[]> path="/admin/models" revision={revision}>
      {(items) => <div className="grid gap-4 md:grid-cols-2">
        {items.map((item) => <article key={item.id} className={panelClass}>
          <div className="flex flex-wrap items-start justify-between gap-2">
            <div>
              <h2 className="font-semibold [overflow-wrap:anywhere]">{item.display_name}</h2>
              <p className="font-mono text-xs text-muted-foreground">{item.role} · {item.model_name}</p>
            </div>
            <Badge
              variant="outline"
              className={item.configured ? "border-success/50 bg-success/10 text-success" : "border-warning/60 bg-warning/15 text-warning-foreground"}
            >
              {item.configured ? "Configured" : "Missing env vars"}
            </Badge>
          </div>
          <Fields values={{
            Provider: providerTypeLabels[item.provider_type] ?? item.provider_type,
            Capabilities: item.capabilities.map((capability) => capabilityLabels[capability] ?? label(capability)).join(", ") || "None",
            "Base URL": item.base_url ?? "Not set",
            "API key": item.api_key_configured ? "Configured via env" : "Missing",
            "Env vars": `${item.env_base_url}, ${item.env_api_key}`,
          }} />
          <Button variant="outline" size="sm" onClick={() => setSelected(selected === item.id ? undefined : item.id)}>
            {selected === item.id ? "Hide details" : "Inspect role"}
          </Button>
        </article>)}
      </div>}
    </Data>
    {selected && <Data<RoleModelView> path={"/admin/models/" + segment(selected)} revision={revision}>
      {(model) => <section className={panelClass} aria-label="Role configuration details">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 className="font-semibold [overflow-wrap:anywhere]">{model.display_name}</h2>
          <Button variant="ghost" onClick={() => setSelected(undefined)}>Close</Button>
        </div>
        <Fields values={{
          ID: model.id,
          Role: model.role,
          "Model name": model.model_name,
          "Provider type": providerTypeLabels[model.provider_type] ?? model.provider_type,
          "Base URL": model.base_url ?? "Not set",
          "API key": model.api_key_configured ? "Configured" : "Missing",
          "Base URL env var": model.env_base_url,
          "API key env var": model.env_api_key,
        }} />
      </section>}
    </Data>}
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
    <BillingPolicy onSaved={reload} />
    <Data<Flags> path="/admin/flags" revision={revision}>{(data) =>
      <FlagEditor key={data.version + ":" + revision} data={data} reload={reload} />}</Data>
    <Button variant="outline" onClick={reload}>Reload current flags</Button>
  </>;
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
  const sections: Record<string, { title: string; description?: string; content: ReactNode }> = {
    overview: { title: "Operations overview", content: <Overview revision={revision} /> },
    users: { title: "Accounts", content: <Users {...{ revision, reload }} /> },
    models: {
      title: "Model roles",
      description: "Read-only status for the 4 hardcoded model roles configured via environment variables.",
      content: <Models revision={revision} />,
    },
    credits: { title: "Credits and reconciliation", content: <CreditsPanel {...{ revision, reload }} /> },
    usage: { title: "Usage and spend", content: <AdminUsage {...{ revision, reload }} /> },
    settings: { title: "Settings and flags", content: <SettingsPanel revision={revision} reload={refresh} /> },
    audit: { title: "Audit log", content: <AuditLog revision={revision} /> },
  };
  const { title, description, content } = sections[section] ?? sections.overview;
  return <section className="space-y-4"><Heading title={title} description={description} />
    {notice && <Alert role="status"><AlertDescription>{notice}</AlertDescription></Alert>}
    {content}
  </section>;
}
