"use client";

import { useState, type FormEvent, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { apiMessage } from "@/lib/live-api";
import { Data, Heading, RecordTable, date } from "./data";
import { Operation } from "./operation";
import { useSession } from "./session";

type Project = { id: string; name: string };
type Device = { device_id: string; name: string; online: boolean; sims: { sim_id: string; label: string }[] };
type ApiKey = { id: string; name: string; scopes: string[]; revoked_at: string | null; expires_at: string };
type Webhook = { id: string; url: string; disabled_at: string | null };
type Delivery = { id: string; event: { type?: string }; attempts: number; delivered_at: string | null; failed_at: string | null };
type Sandbox = { id: string; status: string; events: { status: string; elapsed_ms: number }[] };
type CallStatus = { call_id: string; device_id: string; status: string; connected_duration_seconds: number };

const scopes = ["devices:read", "calls:create", "calls:read", "calls:control"];
const selectStyle = "h-9 rounded-md border border-input bg-background px-3 text-sm";

function Panel({ title, children }: { title: string; children: ReactNode }) {
  return <Card className="min-w-0">
    <CardHeader><CardTitle>{title}</CardTitle></CardHeader>
    <CardContent className="space-y-4">{children}</CardContent>
  </Card>;
}

function useAction() {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState("");
  async function run(operation: () => Promise<void>) {
    if (pending) return;
    setPending(true);
    setError("");
    try { await operation(); } catch (error) { setError(apiMessage(error)); }
    finally { setPending(false); }
  }
  return { pending, error, run };
}

export function Developers() {
  const { api } = useSession();
  const [project, setProject] = useState("");
  const [revision, setRevision] = useState(0);
  const action = useAction();
  return <div className="space-y-6">
    <Heading title="Developer console" description="Manage Voice API access, test call flows, and monitor webhooks." />
    <Data<Project[]> path="/projects" revision={revision}>{(projects) => {
      const selected = projects.find((item) => item.id === project) ?? projects[0];
      return <>
        <Panel title="Projects">
      <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => {
        event.preventDefault();
        const form = event.currentTarget;
        const name = String(new FormData(form).get("name"));
        void action.run(async () => {
          const created = await api.request<Project>("/projects", { method: "POST", body: { name } });
          setProject(created.id);
          setRevision((value) => value + 1);
          form.reset();
        });
      }}>
        <label className="space-y-1 text-sm">Project name<Input name="name" required maxLength={120} /></label>
        <Button type="submit" disabled={action.pending}>Create project</Button>
      </form>
      {action.error && <p role="alert" className="text-sm text-destructive">{action.error}</p>}
      {selected ? <label className="flex flex-wrap items-center gap-2 text-sm">Active project
        <select className={selectStyle} value={selected.id}
          onChange={(event) => setProject(event.target.value)}>
          {projects.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
        </select>
      </label> : <p className="text-sm text-muted-foreground">Create a project to begin.</p>}
        </Panel>
        {selected && <ProjectPanels key={selected.id} project={selected} />}
      </>;
    }}</Data>
  </div>;
}

function SecretBanner({
  secret,
  onDismiss,
}: {
  secret: { label: string; value: string };
  onDismiss: () => void;
}) {
  const [copied, setCopied] = useState(false);
  return <div role="status" className="space-y-2 rounded-lg border border-primary/30 bg-muted/40 p-4">
    <p className="font-medium">{secret.label}</p>
    <p className="text-sm text-muted-foreground">Copy this secret now. It’s shown once.</p>
    <div className="flex flex-wrap gap-2">
      <Input aria-label={secret.label} readOnly value={secret.value} className="min-w-0 flex-1 font-mono text-xs"
        onFocus={(event) => event.currentTarget.select()} />
      <Button type="button" variant="secondary" onClick={() => {
        void navigator.clipboard?.writeText(secret.value);
        setCopied(true);
      }}>{copied ? "Copied" : "Copy"}</Button>
      <Button type="button" variant="outline" onClick={onDismiss}>Dismiss</Button>
    </div>
  </div>;
}

function ProjectPanels({ project }: { project: Project }) {
  const { api } = useSession();
  const path = "/projects/" + encodeURIComponent(project.id);
  const [deviceRevision, setDeviceRevision] = useState(0);
  const [keyRevision, setKeyRevision] = useState(0);
  const [webhookRevision, setWebhookRevision] = useState(0);
  const [keySecret, setKeySecret] = useState<{ label: string; value: string }>();
  const [webhookSecret, setWebhookSecret] = useState<{ label: string; value: string }>();
  const [sandbox, setSandbox] = useState<Sandbox>();
  const [deliveryEndpoint, setDeliveryEndpoint] = useState("");
  const deviceAction = useAction();
  const sandboxAction = useAction();
  const keyAction = useAction();
  const webhookAction = useAction();
  const submit = (
    event: FormEvent<HTMLFormElement>,
    action: ReturnType<typeof useAction>,
    run: (data: FormData) => Promise<void>,
    onDone: () => void,
  ) => {
    event.preventDefault();
    const form = event.currentTarget;
    const data = new FormData(form);
    void action.run(async () => { await run(data); form.reset(); onDone(); });
  };

  return <div className="space-y-4">
    <div className="grid items-start gap-4 xl:grid-cols-2">
      <Panel title="Devices and SIMs">
        {deviceAction.error && <p role="alert" className="text-sm text-destructive">{deviceAction.error}</p>}
        <Data<Device[]> path="/gateway/devices" revision={deviceRevision}>{(devices) =>
          <Data<Device[]> path={path + "/devices"} revision={deviceRevision}>{(granted) =>
            <RecordTable items={devices} columns={["Android device", "SIMs", "Access"]} rowKey={(item) => item.device_id}
              row={(item) => {
                const allowed = granted.some((entry) => entry.device_id === item.device_id);
                return [
                  <span key="device">{item.name}<span className="block text-xs text-muted-foreground">{item.online ? "Online" : "Offline"}</span></span>,
                  item.sims.map((sim) => sim.label || sim.sim_id).join(", ") || "No SIM reported",
                  <Button key="grant" type="button" size="sm" variant="outline" disabled={deviceAction.pending}
                    onClick={() => void deviceAction.run(async () => {
                      await api.request(path + "/devices/" + encodeURIComponent(item.device_id), { method: allowed ? "DELETE" : "PUT" });
                      setDeviceRevision((value) => value + 1);
                    })}>{allowed ? "Remove access" : "Grant access"}</Button>,
                ];
              }} />
          }</Data>
        }</Data>
      </Panel>
      <Panel title="Call sandbox">
        <p className="text-sm text-muted-foreground">Simulate a call lifecycle without dialing a phone.</p>
        {sandboxAction.error && <p role="alert" className="text-sm text-destructive">{sandboxAction.error}</p>}
        <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => submit(event, sandboxAction, async (data) => {
          setSandbox(await api.request<Sandbox>(path + "/sandbox/calls", {
            method: "POST", body: { scenario: data.get("scenario") },
          }));
        }, () => {})}>
          <label className="grid gap-1 text-sm">Scenario<select name="scenario" className={selectStyle}>
            <option value="answered">Answered</option><option value="busy">Recipient busy</option>
            <option value="no_answer">No answer</option><option value="failed">Failed</option>
          </select></label>
          <Button type="submit" disabled={sandboxAction.pending}>Run simulation</Button>
        </form>
        {sandbox && <div role="status">
          <RecordTable items={sandbox.events} columns={["Status", "Elapsed time"]}
            rowKey={(event) => event.status} row={(event) => [event.status, `${event.elapsed_ms} ms`]} />
        </div>}
      </Panel>
    </div>
    <Panel title="API keys">
      {keyAction.error && <p role="alert" className="text-sm text-destructive">{keyAction.error}</p>}
      {keySecret && <SecretBanner secret={keySecret} onDismiss={() => setKeySecret(undefined)} />}
      <form className="space-y-3" onSubmit={(event) => submit(event, keyAction, async (data) => {
        const selectedScopes = data.getAll("scopes");
        if (selectedScopes.length === 0) throw new Error("Select at least one scope.");
        setKeySecret(undefined);
        const issued = await api.request<{ secret: string }>(path + "/api-keys", {
          method: "POST", body: {
            name: data.get("name"), scopes: selectedScopes,
            device_id: data.get("device") || null, expires_in_days: Number(data.get("days")),
          },
        });
        setKeySecret({ label: "API key", value: issued.secret });
      }, () => setKeyRevision((value) => value + 1))}>
        <div className="grid gap-3 sm:grid-cols-3">
          <label className="grid gap-1 text-sm">Key name<Input name="name" maxLength={120} required /></label>
          <label className="grid gap-1 text-sm">Expiry in days<Input name="days" type="number" min={1} max={365} defaultValue={90} required /></label>
          <Data<Device[]> path={path + "/devices"} revision={deviceRevision}>{(devices) =>
            <label className="grid gap-1 text-sm">Device access<select name="device" className={selectStyle}>
              <option value="">All granted devices</option>
              {devices.map((item) => <option key={item.device_id} value={item.device_id}>{item.name}</option>)}
            </select></label>
          }</Data>
        </div>
        <fieldset className="flex flex-wrap gap-3 text-sm">
          <legend className="mb-2 font-medium">Scopes</legend>
          {scopes.map((scope) => <label key={scope} className="flex items-center gap-1.5">
            <input type="checkbox" name="scopes" value={scope} defaultChecked={scope === "devices:read"} />{scope}
          </label>)}
        </fieldset>
        <Button type="submit" disabled={keyAction.pending}>Create key</Button>
      </form>
      <Data<ApiKey[]> path={path + "/api-keys"} revision={keyRevision}>{(keys) =>
        <RecordTable items={keys} columns={["Key", "Scopes", "Expires", "Actions"]} rowKey={(key) => key.id}
          row={(key) => [
            key.name, key.scopes.join(", "), date(key.expires_at),
            key.revoked_at ? "Revoked" : <div key="actions" className="flex flex-wrap gap-2">
              <Operation label="Rotate key" description="Create a replacement and revoke this key."
                run={async () => {
                  setKeySecret(undefined);
                  const replacement = await api.request<{ secret: string }>(path + "/api-keys/" + key.id + "/rotate", { method: "POST" });
                  setKeySecret({ label: "Replacement API key", value: replacement.secret });
                  setKeyRevision((value) => value + 1);
                }} />
              <Operation label="Revoke key" destructive description="Requests using this key will lose access."
                run={async () => {
                  await api.request(path + "/api-keys/" + key.id, { method: "DELETE" });
                  setKeyRevision((value) => value + 1);
                }} />
            </div>,
          ]} />
      }</Data>
    </Panel>
    <Panel title="Signed webhooks">
      {webhookAction.error && <p role="alert" className="text-sm text-destructive">{webhookAction.error}</p>}
      {webhookSecret && <SecretBanner secret={webhookSecret} onDismiss={() => setWebhookSecret(undefined)} />}
      <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => submit(event, webhookAction, async (data) => {
        setWebhookSecret(undefined);
        const endpoint = await api.request<{ secret: string }>(path + "/webhooks", {
          method: "POST", body: { url: data.get("url") },
        });
        setWebhookSecret({ label: "Webhook signing secret", value: endpoint.secret });
      }, () => setWebhookRevision((value) => value + 1))}>
        <label className="grid min-w-48 flex-1 gap-1 text-sm">HTTPS endpoint
          <Input name="url" type="url" placeholder="https://example.com/dialo" maxLength={2048} required />
        </label>
        <Button type="submit" disabled={webhookAction.pending}>Add webhook</Button>
      </form>
      <Data<Webhook[]> path={path + "/webhooks"} revision={webhookRevision}>{(hooks) =>
        <RecordTable items={hooks} columns={["Endpoint", "Status", "Actions"]} rowKey={(hook) => hook.id}
          row={(hook) => [hook.url, hook.disabled_at ? "Disabled" : "Active", <div key="actions" className="flex flex-wrap gap-2">
            <Button type="button" size="sm" variant="outline" onClick={() => setDeliveryEndpoint(hook.id)}>Deliveries</Button>
            {!hook.disabled_at && <Operation label="Disable webhook" destructive description="Stop sending new events to this endpoint."
              run={async () => {
                await api.request(path + "/webhooks/" + hook.id, { method: "DELETE" });
                setWebhookRevision((value) => value + 1);
              }} />}
          </div>]} />
      }</Data>
      {deliveryEndpoint && <Data<Delivery[]> path={path + "/webhooks/" + deliveryEndpoint + "/deliveries"} revision={webhookRevision}>
        {(deliveries) => <RecordTable items={deliveries} columns={["Event", "Attempts", "Status", "Action"]} rowKey={(item) => item.id}
          row={(item) => [
            item.event.type ?? "Call event", item.attempts, item.delivered_at ? "Delivered" : item.failed_at ? "Failed" : "Pending",
            item.failed_at ? <Operation key="replay" label="Replay" description="Queue another delivery for this event."
              run={async () => {
                await api.request(path + "/webhooks/" + deliveryEndpoint + "/deliveries/" + item.id + "/replay", { method: "POST" });
                setWebhookRevision((value) => value + 1);
              }} /> : null,
          ]} />}
      </Data>}
    </Panel>
    <Panel title="Recent calls">
      <Data<CallStatus[]> path={path + "/calls"}>{(calls) =>
        <RecordTable items={calls} columns={["Call ID", "Device", "Status", "Connected"]} rowKey={(call) => call.call_id}
          row={(call) => [call.call_id, call.device_id, call.status, `${call.connected_duration_seconds} s`]} />
      }</Data>
    </Panel>
  </div>;
}
