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
import { queryString } from "@/lib/live-api";
import { Data, Fields, Heading, RecordTable, Records, date } from "./data";
import { Operation } from "./operation";
import { useSession } from "./session";

interface User {
  id: string;
  email: string | null;
  display_name: string | null;
  role: string;
  status: string;
  created_at: string;
}

interface Audit {
  id: string;
  actor_id: string;
  request_id: string;
  action: string;
  target: string;
  reason: string;
  created_at: string;
}

interface Flags {
  version: number;
  flags: Record<string, boolean>;
}

const roles = ["user", "admin", "super_admin"];
const segment = encodeURIComponent;
const panelClass = "min-w-0 space-y-4 rounded-lg border border-border bg-card p-4 sm:p-5";

function label(name: string) {
  return name.replaceAll("_", " ");
}

function Search({ fields, submit }: { fields: string[]; submit: (values: Record<string, string>) => void }) {
  const id = useId();
  return (
    <form
      className="grid items-end gap-3 rounded-lg border border-border bg-card p-4 sm:grid-cols-3"
      onSubmit={(event) => {
        event.preventDefault();
        submit(
          Object.fromEntries(
            [...new FormData(event.currentTarget)].map(([key, value]) => [key, String(value).trim()])
          )
        );
      }}
    >
      {fields.map((key) => (
        <FormField key={key} id={`${id}-${key}`} label={key === "q" ? "Search accounts" : label(key)} className="min-w-0 capitalize">
          {(props) => <Input {...props} name={key} />}
        </FormField>
      ))}
      <Button type="submit" className="sm:justify-self-start">
        Filter
      </Button>
    </form>
  );
}

function EditorField({
  name,
  value,
  change,
  choices,
  type,
}: {
  name: string;
  value: string;
  change: (value: string) => void;
  choices?: string[];
  type?: string;
}) {
  const id = useId();
  return (
    <FormField id={id} label={label(name)} className="min-w-0 capitalize">
      {(props) =>
        choices ? (
          <NativeSelect {...props} className="w-full" value={value} onChange={(event) => change(event.target.value)}>
            {choices.map((choice) => (
              <NativeSelectOption key={choice}>{choice}</NativeSelectOption>
            ))}
          </NativeSelect>
        ) : (
          <Input {...props} value={value} type={type ?? "text"} onChange={(event) => change(event.target.value)} />
        )
      }
    </FormField>
  );
}

function mutationNotice(reload: () => void, setNotice: (value: string) => void) {
  reload();
  setNotice("Change recorded.");
}

function Users({ revision, reload }: { revision: number; reload: () => void }) {
  const { api, profile } = useSession();
  const [filters, setFilters] = useState("");
  const [selected, setSelected] = useState<User>();
  return (
    <>
      <Search
        fields={["q", "status"]}
        submit={(values) => {
          setFilters(queryString(values));
          setSelected(undefined);
        }}
      />
      <Records<User>
        path={"/admin/users" + filters}
        revision={revision}
        rowKey={(user) => user.id}
        columns={["Account", "ID", "Role", "Status", "Created", "Actions"]}
        row={(user) => [
          user.display_name || user.email,
          user.id,
          user.role,
          user.status,
          date(user.created_at),
          <Button key="action" variant="outline" onClick={() => setSelected(user)}>
            Manage
          </Button>,
        ]}
      />
      {selected && (
        <UserActions
          key={selected.id + revision}
          user={selected}
          close={() => {
            setSelected(undefined);
            reload();
          }}
          change={async (action, body) => {
            await api.request("/admin/users/" + segment(selected.id) + "/" + action, { method: "PATCH", body });
          }}
          allowed={
            selected.id !== profile.id &&
            selected.status !== "deleted" &&
            (profile.role === "super_admin" || selected.role === "user")
          }
          canChangeRole={profile.role === "super_admin"}
        />
      )}
    </>
  );
}

function UserActions({
  user,
  close,
  change,
  allowed,
  canChangeRole,
}: {
  user: User;
  close: () => void;
  change: (action: string, body: unknown) => Promise<void>;
  allowed: boolean;
  canChangeRole: boolean;
}) {
  const [role, setRole] = useState(user.role);
  return (
    <section className={panelClass}>
      <Fields values={{ Account: user.display_name, Email: user.email, ID: user.id, Status: user.status, Role: user.role }} />
      {allowed && (
        <Operation
          reason
          label={user.status === "suspended" ? "Reactivate account" : "Suspend account"}
          description="Update the account’s access. Suspension revokes all of its device sessions."
          run={async (reason) => {
            await change("status", { reason, suspended: user.status !== "suspended" });
            close();
          }}
        />
      )}
      {allowed && canChangeRole && (
        <Operation
          reason
          label="Change role"
          submitDisabled={role === user.role}
          description={`Assign the ${role} role to this account.`}
          run={async (reason) => {
            await change("role", { reason, role });
            close();
          }}
        >
          <EditorField name="Role" value={role} change={setRole} choices={roles} />
        </Operation>
      )}
    </section>
  );
}

function SettingsPanel({ revision, reload }: { revision: number; reload: () => void }) {
  const { profile } = useSession();
  if (profile.role !== "super_admin") {
    return (
      <DisabledState
        title="Settings and feature flags"
        reason="Settings and feature flags require Super Admin access."
      />
    );
  }
  return (
    <>
      <Data<Flags> path="/admin/flags" revision={revision}>
        {(data) => <FlagEditor key={data.version + ":" + revision} data={data} reload={reload} />}
      </Data>
      <Button variant="outline" onClick={reload}>
        Reload current flags
      </Button>
    </>
  );
}

function FlagEditor({ data, reload }: { data: Flags; reload: () => void }) {
  const { api } = useSession();
  const [flags, setFlags] = useState(data.flags);
  return (
    <section className={panelClass}>
      <h2 className="font-semibold">Feature flags</h2>
      <div className="flex flex-wrap gap-x-4">
        {Object.entries(flags).map(([key, enabled]) => (
          <FieldLabel key={key} className="min-h-10 capitalize">
            <Checkbox checked={enabled} onCheckedChange={(checked) => setFlags({ ...flags, [key]: checked })} /> {key}
          </FieldLabel>
        ))}
      </div>
      <Operation
        reason
        label="Save feature flags"
        description="Apply these flags to managed Cloud features."
        run={async (reason) => {
          await api.request("/admin/flags", { method: "PUT", body: { reason, version: data.version, flags } });
          reload();
        }}
      />
    </section>
  );
}

function AuditLog({ revision }: { revision: number }) {
  const [filters, setFilters] = useState("");
  return (
    <>
      <Search fields={["actor_id"]} submit={(values) => setFilters(queryString(values))} />
      <Records<Audit>
        path={"/admin/audit" + filters}
        revision={revision}
        rowKey={(item) => item.id}
        columns={["Action", "Actor", "Target", "Reason", "Request ID", "Time"]}
        row={(item) => [item.action, item.actor_id, item.target, item.reason, item.request_id, date(item.created_at)]}
      />
    </>
  );
}

function Overview({ revision }: { revision: number }) {
  return (
    <>
      <Data<{ users_by_status: Record<string, number>; database_ready: boolean }>
        path="/admin/overview"
        revision={revision}
      >
        {(data) => (
          <Fields
            values={{
              "Account counts":
                Object.entries(data.users_by_status)
                  .map(([key, count]) => `${count} ${key}`)
                  .join(", ") || "None",
              Database: data.database_ready ? "Ready" : "Unavailable",
            }}
          />
        )}
      </Data>
      <h2 className="font-semibold">Recent audit events</h2>
      <Data<Audit[]> path="/admin/audit?limit=5" revision={revision}>
        {(items) => (
          <RecordTable
            items={items}
            rowKey={(item) => item.id}
            columns={["Action", "Actor", "Reason", "Time"]}
            row={(item) => [item.action, item.actor_id, item.reason, date(item.created_at)]}
          />
        )}
      </Data>
    </>
  );
}

export function LiveAdmin({ section }: { section: string }) {
  const [revision, setRevision] = useState(0);
  const [notice, setNotice] = useState("");
  const refresh = () => setRevision((current) => current + 1);
  const reload = () => mutationNotice(refresh, setNotice);
  const sections: Record<string, { title: string; description?: string; content: ReactNode }> = {
    overview: { title: "Operations overview", content: <Overview revision={revision} /> },
    users: { title: "Accounts", content: <Users {...{ revision, reload }} /> },
    settings: { title: "Feature flags", content: <SettingsPanel revision={revision} reload={refresh} /> },
    audit: { title: "Audit log", content: <AuditLog revision={revision} /> },
  };
  const { title, description, content } = sections[section] ?? sections.overview;
  return (
    <section className="space-y-4">
      <Heading title={title} description={description} />
      {notice && (
        <Alert role="status">
          <AlertDescription>{notice}</AlertDescription>
        </Alert>
      )}
      {content}
    </section>
  );
}
