"use client";

import { useState } from "react";
import Link from "next/link";
import { ArrowLeft } from "lucide-react";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { credits } from "@/lib/live-api";
import { Data, Fields, Heading, RecordTable, Records, date, metrics } from "./data";
import { Operation } from "./operation";
import { GoogleProof, useSession } from "./session";
import { TraceDirectory } from "./traces";

interface Wallet { available_microcredits: string; reserved_microcredits: string }
interface Flags { chat: boolean; live: boolean; images: boolean; history: boolean; tracing: boolean }
interface RuntimeConfig { flags: Flags; user_requests_per_minute: number; live_session_seconds: number }
interface Preferences {
  history_enabled: boolean; metadata_tracing_enabled: boolean; trace_content_enabled: boolean;
  history_retention_days: number; trace_retention_days: number;
}
interface Model {
  id: string; display_name: string; provider_name: string; capabilities: string[]; available: boolean;
  pricing: { credits_per_unit: Record<string, string>; version: number; effective_at: string };
}
interface Usage {
  id: string; model_id: string; capability: string; status: string; created_at: string;
  usage: Record<string, number> | null; charged_microcredits: string | null;
}
interface Transaction { id: string; kind: string; created_at: string; amount_microcredits: string }
interface Conversation {
  id: string; title: string; created_at: string; updated_at: string; expires_at: string; message_count: number;
}
interface DeviceSession {
  id: string; client: string; device_label: string | null; created_at: string;
  last_activity_at: string; expires_at: string; revoked_at: string | null;
}

function WalletBalance() {
  return <Data<Wallet> path="/wallet">{(wallet) => <Fields values={{
    "Available credits": credits(wallet.available_microcredits), "Reserved credits": credits(wallet.reserved_microcredits),
  }} />}</Data>;
}

function UsageTable() {
  return <Records<Usage> path="/usage" cursor rowKey={(item) => item.id}
    columns={["Request", "Model", "Capability", "State", "Usage", "Charged credits", "Time"]}
    row={(item) => [item.id, item.model_id, item.capability, item.status, metrics(item.usage),
      item.charged_microcredits === null ? "Unavailable" : credits(item.charged_microcredits), date(item.created_at)]} />;
}

function TransactionsTable() {
  return <Records<Transaction> path="/credit-transactions" cursor rowKey={(item) => item.id}
    columns={["Transaction", "Type", "Credits", "Time"]}
    row={(item) => [item.id, item.kind, credits(item.amount_microcredits), date(item.created_at)]} />;
}

function PreferencesPanel() {
  const { api } = useSession();
  const [rev, setRev] = useState(0);
  return <Data<Preferences> path="/preferences" revision={rev}>{(p) => <>
    <Fields values={{ "Cloud conversation history": p.history_enabled ? "On" : "Off",
      "Trace metadata": p.metadata_tracing_enabled ? "On" : "Off",
      "Diagnostic content": p.trace_content_enabled ? "On" : "Off",
      "History retention": p.history_retention_days + " days", "Trace retention": p.trace_retention_days + " days",
    }} />
    <p className="text-sm text-muted-foreground">Metadata tracing is enabled by default. Conversation history and diagnostic content are independent opt-ins. You can delete existing history or diagnostic content from its own view.</p>
    <div className="flex flex-wrap gap-2">{([
      ["history_enabled", "conversation history"], ["metadata_tracing_enabled", "trace metadata"],
      ["trace_content_enabled", "diagnostic content sharing"],
    ] as const).map(([key, label]) => <Operation key={key} label={(p[key] ? "Disable " : "Enable ") + label}
      description={key === "trace_content_enabled"
        ? "This controls whether eligible redacted diagnostic text may be collected and accessed with an audited reason. Turning it off immediately blocks access."
        : "This setting applies to new Cloud activity. Existing records remain available until deletion or expiry."}
      run={async () => { await api.request("/preferences", { method: "PATCH", body: { [key]: !p[key] } }); setRev(rev + 1); }} />)}</div>
  </>}</Data>;
}

function SessionsPanel() {
  const { api, broadcastSessionChange } = useSession();
  const [rev, setRev] = useState(0);
  return <Records<DeviceSession> path="/sessions" revision={rev} rowKey={(item) => item.id}
    columns={["Device", "Created", "Last active", "Expiry", "Status", "Action"]}
    row={(item) => {
      const current = item.id === api.sessionId;
      const expired = Date.parse(item.expires_at) <= Date.now();
      return [item.device_label || item.client, date(item.created_at), date(item.last_activity_at), date(item.expires_at),
        item.revoked_at ? "Revoked" : expired ? "Expired" : current ? "Current" : "Active",
        <Operation key="revoke" label="Revoke session" destructive disabled={Boolean(item.revoked_at) || expired}
          description="This device will need to sign in again."
          run={async () => {
            await api.request("/sessions/" + encodeURIComponent(item.id), { method: "DELETE" }, current);
            if (current) { api.clear(); broadcastSessionChange(); } else setRev(rev + 1);
          }} />];
    }} />;
}

function Account() {
  const { api, googleClientId, broadcastSessionChange } = useSession();
  const [deleting, setDeleting] = useState(false);
  return <>
    <Operation label="Sign out" description="Revoke the current browser session." run={async () => { await api.logout(); broadcastSessionChange(); }} />
    <Operation label="Delete Cloud account" destructive
      description="Permanently erase your Cloud account, history and trace content, then revoke all sessions. Retained ledger records are pseudonymized. Backups expire on their configured schedule. Android-local data stays on your device."
      run={async () => setDeleting(true)} />
    {deleting && <div className="space-y-3 rounded-lg border border-border bg-card p-4">
      <p>Verify the same Google account to complete deletion.</p>
      <GoogleProof api={api} clientId={googleClientId} deletion submit={async (proof) => { await api.deleteAccount(proof); broadcastSessionChange(); }} />
      <Button variant="outline" onClick={() => setDeleting(false)}>Cancel deletion</Button>
    </div>}
  </>;
}

function Catalogue() {
  return <Data<Model[]> path="/models">{(items) => <RecordTable items={items} rowKey={(item) => item.id}
    columns={["Model", "Provider", "Capabilities", "Status", "Credit rates", "Price version"]}
    row={(item) => [item.display_name, item.provider_name, item.capabilities.join(", "), item.available ? "Available" : "Unavailable",
      metrics(item.pricing.credits_per_unit, " credits"), `${item.pricing.version} · ${date(item.pricing.effective_at)}`]} />}</Data>;
}

export function LiveConversation({ id }: { id: string }) {
  const { api } = useSession();
  const [deleted, setDeleted] = useState(false);
  const path = "/conversations/" + encodeURIComponent(id);
  return <section className="min-w-0 space-y-4">
    <Link className="inline-flex min-h-10 items-center gap-2 rounded-md text-sm font-medium text-muted-foreground hover:text-foreground" href="/dashboard/conversations">
      <ArrowLeft className="size-4" aria-hidden="true" /> Back to conversations
    </Link>
    {deleted ? <Alert role="status"><AlertDescription>Conversation deleted.</AlertDescription></Alert> :
      <Data<Conversation & { messages: { id: string; role: string; content: string; created_at: string }[] }> path={path}>{(item) => <>
        <Heading title={item.title} description={`Expires ${date(item.expires_at)}`} />
        <Operation label="Delete conversation" destructive description="Permanently delete the saved conversation and messages."
          run={async () => { await api.request(path, { method: "DELETE" }); setDeleted(true); }} />
        <ol className="space-y-3">{item.messages.map((message) => <li key={message.id} className="space-y-2 rounded-lg border border-border bg-card p-4">
          <p className="text-sm text-muted-foreground">{message.role} · {date(message.created_at)}</p>
          <p className="whitespace-pre-wrap [overflow-wrap:anywhere]">{message.content}</p>
        </li>)}</ol>
      </>}</Data>}
  </section>;
}

export function LiveUser({ section }: { section: string }) {
  const { profile } = useSession();
  const name = profile.display_name || profile.email || "Dialo user";
  if (section === "traces") return <TraceDirectory />;
  const sections: Record<string, { title: string; content: React.ReactNode }> = {
    overview: { title: "Overview", content: <>
      <WalletBalance />
      <Data<RuntimeConfig> path="/config">{(config) => <Fields values={{
        "Cloud features": Object.entries(config.flags).filter(([, enabled]) => enabled).map(([flag]) => flag).join(", ") || "All disabled",
        "Requests per minute": config.user_requests_per_minute, "Live session limit": config.live_session_seconds + " seconds",
      }} />}</Data>
      <h2 className="font-semibold">Recent usage</h2><UsageTable />
    </> },
    credits: { title: "Credits", content: <WalletBalance /> },
    models: { title: "AI models", content: <Catalogue /> },
    usage: { title: "Usage", content: <UsageTable /> },
    transactions: { title: "Credit transactions", content: <TransactionsTable /> },
    conversations: { title: "Conversations", content: <Records<Conversation> path="/conversations" rowKey={(item) => item.id}
      columns={["Conversation", "Messages", "Updated", "Expires"]}
      row={(item) => [<Link key="conversation" className="inline-flex min-h-8 items-center font-medium underline underline-offset-4" href={"/dashboard/conversations/" + encodeURIComponent(item.id)}>{item.title}</Link>,
        item.message_count, date(item.updated_at), date(item.expires_at)]} /> },
    sessions: { title: "Device sessions", content: <SessionsPanel /> },
    profile: { title: "Profile", content: <Fields values={{ Name: name, Email: profile.email, "Account ID": profile.id, Role: profile.role, Status: profile.status }} /> },
    preferences: { title: "Preferences", content: <PreferencesPanel /> },
    account: { title: "Account management", content: <Account /> },
    "sign-in": { title: "Signed in", content: <Fields values={{ Account: name, Email: profile.email }} /> },
  };
  const { title, content } = sections[section] ?? sections.overview;
  return <section className="space-y-4"><Heading title={title} />{content}</section>;
}
