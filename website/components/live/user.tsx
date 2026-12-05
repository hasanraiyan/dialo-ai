"use client";

import { useState } from "react";
import { Button } from "@/components/ui/button";
import { Data, Fields, Heading, RecordTable, Records, date } from "./data";
import { Operation } from "./operation";
import { GoogleProof, useSession } from "./session";

interface RuntimeConfig {
  flags: Record<string, boolean>;
  user_requests_per_minute: number;
}

interface DeviceSession {
  id: string;
  client: string;
  device_label: string | null;
  created_at: string;
  last_activity_at: string;
  expires_at: string;
  revoked_at: string | null;
}

interface GatewayDeviceSim {
  sim_id: string;
  carrier: string;
  label: string;
  is_default: boolean;
}

interface GatewayDevice {
  device_id: string;
  name: string;
  is_default: boolean;
  online: boolean;
  availability: string;
  sims: GatewayDeviceSim[];
}

interface OAuthGrant {
  grant_id: string;
  client_id: string;
  scopes: string[];
  require_call_approval: boolean;
  created_at: string;
}

function DevicesPanel() {
  const { api } = useSession();
  const [rev, setRev] = useState(0);
  return (
    <Data<GatewayDevice[]> path="/gateway/devices" revision={rev}>
      {(items) => (
        <RecordTable
          items={items}
          rowKey={(item) => item.device_id}
          columns={["Phone", "Connection", "Availability", "SIMs", "Default", "Action"]}
          row={(item) => [
            item.name,
            item.online ? "Online" : "Offline",
            item.availability === "available" ? "Ready for calls" : "Unavailable",
            item.sims.map((s) => s.label || s.carrier || s.sim_id).join(", ") || "None",
            item.is_default ? "Default" : "Secondary",
            <Operation
              key="revoke"
              label="Revoke device"
              destructive
              description="Disconnect this Android phone from the Dialo gateway."
              run={async () => {
                await api.request("/gateway/devices/" + encodeURIComponent(item.device_id) + "/revoke", {
                  method: "POST",
                });
                setRev((r) => r + 1);
              }}
            />,
          ]}
        />
      )}
    </Data>
  );
}

function ClientsPanel() {
  const { api } = useSession();
  const [rev, setRev] = useState(0);
  return (
    <Data<OAuthGrant[]> path="/oauth/grants" revision={rev}>
      {(items) => (
        <RecordTable
          items={items}
          rowKey={(item) => item.grant_id}
          columns={["AI Client", "Scopes", "Call approval", "Connected", "Action"]}
          row={(item) => [
            item.client_id,
            item.scopes.join(", "),
            item.require_call_approval ? "Required on phone" : "Auto-approved",
            date(item.created_at),
            <Operation
              key="disconnect"
              label="Disconnect"
              destructive
              description="Revoke this AI client's OAuth tokens and telephony access."
              run={async () => {
                await api.request("/oauth/grants/" + encodeURIComponent(item.grant_id), {
                  method: "DELETE",
                });
                setRev((r) => r + 1);
              }}
            />,
          ]}
        />
      )}
    </Data>
  );
}

function SessionsPanel() {
  const { api, broadcastSessionChange } = useSession();
  const [rev, setRev] = useState(0);
  return (
    <Records<DeviceSession>
      path="/sessions"
      revision={rev}
      rowKey={(item) => item.id}
      columns={["Device", "Created", "Last active", "Expiry", "Status", "Action"]}
      row={(item) => {
        const current = item.id === api.sessionId;
        const expired = Date.parse(item.expires_at) <= Date.now();
        return [
          item.device_label || item.client,
          date(item.created_at),
          date(item.last_activity_at),
          date(item.expires_at),
          item.revoked_at ? "Revoked" : expired ? "Expired" : current ? "Current" : "Active",
          <Operation
            key="revoke"
            label="Revoke session"
            destructive
            disabled={Boolean(item.revoked_at) || expired}
            description="This device will need to sign in again."
            run={async () => {
              await api.request("/sessions/" + encodeURIComponent(item.id), { method: "DELETE" }, current);
              if (current) {
                api.clear();
                broadcastSessionChange();
              } else {
                setRev(rev + 1);
              }
            }}
          />,
        ];
      }}
    />
  );
}

function Account() {
  const { api, googleClientId, broadcastSessionChange } = useSession();
  const [deleting, setDeleting] = useState(false);
  return (
    <>
      <Operation
        label="Sign out"
        description="Revoke the current browser session."
        run={async () => {
          await api.logout();
          broadcastSessionChange();
        }}
      />
      <Operation
        label="Delete Cloud account"
        destructive
        description="Permanently erase your Cloud account and revoke all sessions. Android-local data stays on your device."
        run={async () => setDeleting(true)}
      />
      {deleting && (
        <div className="space-y-3 rounded-lg border border-border bg-card p-4">
          <p>Verify the same Google account to complete deletion.</p>
          <GoogleProof
            api={api}
            clientId={googleClientId}
            deletion
            submit={async (proof) => {
              await api.deleteAccount(proof);
              broadcastSessionChange();
            }}
          />
          <Button variant="outline" onClick={() => setDeleting(false)}>
            Cancel deletion
          </Button>
        </div>
      )}
    </>
  );
}

export function LiveUser({ section }: { section: string }) {
  const { profile } = useSession();
  const name = profile.display_name || profile.email || "Dialo user";
  const sections: Record<string, { title: string; content: React.ReactNode }> = {
    overview: {
      title: "Overview",
      content: (
        <>
          <Fields
            values={{
              Name: name,
              Email: profile.email,
              Role: profile.role,
              Status: profile.status,
            }}
          />
          <h2 className="font-semibold">Connected Android devices</h2>
          <DevicesPanel />
          <h2 className="font-semibold">Authorized AI clients</h2>
          <ClientsPanel />
          <Data<RuntimeConfig> path="/config">
            {(config) => (
              <Fields
                values={{
                  "Enabled flags":
                    Object.entries(config.flags)
                      .filter(([, enabled]) => enabled)
                      .map(([flag]) => flag)
                      .join(", ") || "None",
                  "Requests per minute": config.user_requests_per_minute,
                }}
              />
            )}
          </Data>
        </>
      ),
    },
    devices: { title: "Android devices", content: <DevicesPanel /> },
    clients: { title: "Authorized AI clients", content: <ClientsPanel /> },
    sessions: { title: "Device sessions", content: <SessionsPanel /> },
    profile: {
      title: "Profile",
      content: (
        <Fields
          values={{
            Name: name,
            Email: profile.email,
            "Account ID": profile.id,
            Role: profile.role,
            Status: profile.status,
          }}
        />
      ),
    },
    account: { title: "Account management", content: <Account /> },
  };
  const { title, content } = sections[section] ?? sections.overview;
  return (
    <section className="space-y-4">
      <Heading title={title} />
      {content}
    </section>
  );
}
