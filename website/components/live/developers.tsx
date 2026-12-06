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

function ProjectPanels({ project }: { project: Project }) {
  const { api } = useSession();
  const path = "/projects/" + encodeURIComponent(project.id);
  const [revision, setRevision] = useState(0);
  const [secret, setSecret] = useState<{ label: string; value: string }>();
  const [sandbox, setSandbox] = useState<Sandbox>();
  const [deliveryEndpoint, setDeliveryEndpoint] = useState("");
  const action = useAction();
  const refresh = () => setRevision((value) => value + 1);
  const submit = (event: FormEvent<HTMLFormElement>, run: (data: FormData) => Promise<void>) => {
    event.preventDefault();
    const form = event.currentTarget;
    const data = new FormData(form);
    void action.run(async () => { await run(data); form.reset(); refresh(); });
  };

  return <div className="space-y-4">
    {action.error && <p role="alert" className="text-sm text-destructive">{action.error}</p>}
    {secret && <div role="status" className="space-y-2 rounded-lg border border-primary/30 bg-card p-4">
      <p className="font-medium">{secret.label}</p>
      <p className="text-sm text-muted-foreground">Copy this secret now. It’s shown once.</p>
      <Input aria-label={secret.label} readOnly value={secret.value}
        onFocus={(event) => event.currentTarget.select()} />
      <Button variant="outline" onClick={() => setSecret(undefined)}>Dismiss</Button>
    </div>}
    <div className="grid items-start gap-4 xl:grid-cols-2">
      <Panel title="Devices and SIMs">
        <Data<Device[]> path="/gateway/devices" revision={revision}>{(devices) =>
          <Data<Device[]> path={path + "/devices"} revision={revision}>{(granted) =>
            <RecordTable items={devices} columns={["Android device", "SIMs", "Access"]} rowKey={(item) => item.device_id}
              row={(item) => {
                const allowed = granted.some((entry) => entry.device_id === item.device_id);
                return [
                  <span key="device">{item.name}<span className="block text-xs text-muted-foreground">{item.online ? "Online" : "Offline"}</span></span>,
                  item.sims.map((sim) => sim.label || sim.sim_id).join(", ") || "No SIM reported",
                  <Button key="grant" size="sm" variant="outline" disabled={action.pending}
                    onClick={() => void action.run(async () => {
                      await api.request(path + "/devices/" + encodeURIComponent(item.device_id), { method: allowed ? "DELETE" : "PUT" });
                      refresh();
                    })}>{allowed ? "Remove access" : "Grant access"}</Button>,
                ];
              }} />
          }</Data>
        }</Data>
      </Panel>
      <Panel title="Call sandbox">
        <p className="text-sm text-muted-foreground">Simulate a call lifecycle without dialing a phone.</p>
        <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => submit(event, async (data) => {
          setSandbox(await api.request<Sandbox>(path + "/sandbox/calls", {
            method: "POST", body: { scenario: data.get("scenario") },
          }));
        })}>
          <label className="grid gap-1 text-sm">Scenario<select name="scenario" className={selectStyle}>
            <option value="answered">Answered</option><option value="busy">Recipient busy</option>
            <option value="no_answer">No answer</option><option value="failed">Failed</option>
          </select></label>
          <Button type="submit" disabled={action.pending}>Run simulation</Button>
        </form>
        {sandbox && <div role="status">
          <RecordTable items={sandbox.events} columns={["Status", "Elapsed time"]}
            rowKey={(event) => event.status} row={(event) => [event.status, `${event.elapsed_ms} ms`]} />
        </div>}
      </Panel>
    </div>
    <Panel title="API keys">
      <form className="space-y-3" onSubmit={(event) => submit(event, async (data) => {
        setSecret(undefined);
        const issued = await api.request<{ secret: string }>(path + "/api-keys", {
          method: "POST", body: {
            name: data.get("name"), scopes: data.getAll("scopes"),
            device_id: data.get("device") || null, expires_in_days: Number(data.get("days")),
          },
        });
        setSecret({ label: "API key", value: issued.secret });
      })}>
        <div className="grid gap-3 sm:grid-cols-3">
          <label className="grid gap-1 text-sm">Key name<Input name="name" maxLength={120} required /></label>
          <label className="grid gap-1 text-sm">Expiry in days<Input name="days" type="number" min={1} max={365} defaultValue={90} required /></label>
          <Data<Device[]> path={path + "/devices"} revision={revision}>{(devices) =>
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
        <Button type="submit" disabled={action.pending}>Create key</Button>
      </form>
      <Data<ApiKey[]> path={path + "/api-keys"} revision={revision}>{(keys) =>
        <RecordTable items={keys} columns={["Key", "Scopes", "Expires", "Actions"]} rowKey={(key) => key.id}
          row={(key) => [
            key.name, key.scopes.join(", "), date(key.expires_at),
            key.revoked_at ? "Revoked" : <div key="actions" className="flex flex-wrap gap-2">
              <Operation label="Rotate key" description="Create a replacement and revoke this key."
                run={async () => {
                  setSecret(undefined);
                  const replacement = await api.request<{ secret: string }>(path + "/api-keys/" + key.id + "/rotate", { method: "POST" });
                  setSecret({ label: "Replacement API key", value: replacement.secret }); refresh();
                }} />
              <Operation label="Revoke key" destructive description="Requests using this key will lose access."
                run={async () => { await api.request(path + "/api-keys/" + key.id, { method: "DELETE" }); refresh(); }} />
            </div>,
          ]} />
      }</Data>
    </Panel>
    <Panel title="Signed webhooks">
      <form className="flex flex-wrap items-end gap-3" onSubmit={(event) => submit(event, async (data) => {
        setSecret(undefined);
        const endpoint = await api.request<{ secret: string }>(path + "/webhooks", {
          method: "POST", body: { url: data.get("url") },
        });
        setSecret({ label: "Webhook signing secret", value: endpoint.secret });
      })}>
        <label className="grid min-w-48 flex-1 gap-1 text-sm">HTTPS endpoint
          <Input name="url" type="url" placeholder="https://example.com/dialo" maxLength={2048} required />
        </label>
        <Button type="submit" disabled={action.pending}>Add webhook</Button>
      </form>
      <Data<Webhook[]> path={path + "/webhooks"} revision={revision}>{(hooks) =>
        <RecordTable items={hooks} columns={["Endpoint", "Status", "Actions"]} rowKey={(hook) => hook.id}
          row={(hook) => [hook.url, hook.disabled_at ? "Disabled" : "Active", <div key="actions" className="flex flex-wrap gap-2">
            <Button size="sm" variant="outline" onClick={() => setDeliveryEndpoint(hook.id)}>Deliveries</Button>
            {!hook.disabled_at && <Operation label="Disable webhook" destructive description="Stop sending new events to this endpoint."
              run={async () => { await api.request(path + "/webhooks/" + hook.id, { method: "DELETE" }); refresh(); }} />}
          </div>]} />
      }</Data>
      {deliveryEndpoint && <Data<Delivery[]> path={path + "/webhooks/" + deliveryEndpoint + "/deliveries"} revision={revision}>
        {(deliveries) => <RecordTable items={deliveries} columns={["Event", "Attempts", "Status", "Action"]} rowKey={(item) => item.id}
          row={(item) => [
            item.event.type ?? "Call event", item.attempts, item.delivered_at ? "Delivered" : item.failed_at ? "Failed" : "Pending",
            item.failed_at ? <Operation key="replay" label="Replay" description="Queue another delivery for this event."
              run={async () => {
                await api.request(path + "/webhooks/" + deliveryEndpoint + "/deliveries/" + item.id + "/replay", { method: "POST" }); refresh();
              }} /> : null,
          ]} />}
      </Data>}
    </Panel>
    <Panel title="Recent calls">
      <Data<CallStatus[]> path={path + "/calls"} revision={revision}>{(calls) =>
        <RecordTable items={calls} columns={["Call ID", "Device", "Status", "Connected"]} rowKey={(call) => call.call_id}
          row={(call) => [call.call_id, call.device_id, call.status, `${call.connected_duration_seconds} s`]} />
      }</Data>
    </Panel>
  </div>;
}
