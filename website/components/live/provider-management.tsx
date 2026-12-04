"use client";

import Link from "next/link";
import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from "react";
import { CircleAlert, MoreHorizontal, Plus } from "lucide-react";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardAction, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { FieldLabel } from "@/components/ui/field";
import { Input } from "@/components/ui/input";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { Sheet, SheetContent, SheetDescription, SheetHeader, SheetTitle } from "@/components/ui/sheet";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { DataTable } from "@/components/patterns/data-table";
import { FormField } from "@/components/patterns/form-field";
import { EmptyState } from "@/components/patterns/state-view";
import { apiMessage } from "@/lib/live-api";
import { Data, date } from "./data";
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

const providerIdPattern = /^[a-z0-9][a-z0-9_-]{0,79}$/;
const importLimit = 25;
const pageSize = 25;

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

function ProviderStatusBadge({ enabled }: { enabled: boolean }) {
  return (
    <Badge
      variant="outline"
      className={enabled ? "border-success/50 bg-success/10 text-success" : "border-border bg-muted text-muted-foreground"}
    >
      {enabled ? "Enabled" : "Disabled"}
    </Badge>
  );
}

function CredentialReadinessBadge({ ready }: { ready: boolean }) {
  return (
    <Badge
      variant="outline"
      className={ready ? "border-success/50 bg-success/10 text-success" : "border-warning/60 bg-warning/15 text-warning-foreground"}
    >
      {ready ? "Ready" : "No eligible key"}
    </Badge>
  );
}

function CredentialStateBadge({ credential }: { credential: Credential }) {
  if (credential.revoked) {
    return (
      <Badge variant="outline" className="border-destructive/50 bg-destructive/10 text-destructive">
        Revoked
      </Badge>
    );
  }
  if (credential.enabled) {
    return (
      <Badge variant="outline" className="border-success/50 bg-success/10 text-success">
        Active
      </Badge>
    );
  }
  return (
    <Badge variant="outline" className="border-border bg-muted text-muted-foreground">
      Disabled
    </Badge>
  );
}

function ReasonedConfirmDialog({
  open,
  onOpenChange,
  title,
  description,
  confirmLabel,
  destructive = false,
  children,
  onConfirm,
  onCancel,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: string;
  description: string;
  confirmLabel: string;
  destructive?: boolean;
  children?: ReactNode;
  onConfirm: (reason: string) => Promise<void>;
  onCancel?: () => void;
}) {
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  const reasonId = useId();

  const handleClose = (nextOpen: boolean) => {
    if (busy) return;
    if (!nextOpen) {
      onCancel?.();
      setReason("");
      setError("");
    }
    onOpenChange(nextOpen);
  };

  const handleConfirm = async () => {
    if (inFlight.current || !reason.trim()) return;
    inFlight.current = true;
    setBusy(true);
    setError("");
    try {
      await onConfirm(reason.trim());
      setReason("");
      onOpenChange(false);
    } catch (failure) {
      setError(failure instanceof TypeError ? failure.message : apiMessage(failure));
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  };

  return (
    <Dialog open={open} onOpenChange={handleClose}>
      <DialogContent className="sm:max-w-lg">
        <DialogHeader>
          <DialogTitle>{title}</DialogTitle>
          <DialogDescription>{description}</DialogDescription>
        </DialogHeader>
        <div className="space-y-4">
          {children}
          <FormField id={reasonId} label="Reason" required>
            {(props) => (
              <Input
                {...props}
                maxLength={500}
                value={reason}
                placeholder="Document why this change is being made"
                onChange={(event) => setReason(event.target.value)}
              />
            )}
          </FormField>
          {busy && (
            <p role="status" className="text-xs text-muted-foreground">
              Working…
            </p>
          )}
          {error && (
            <Alert variant="destructive">
              <CircleAlert aria-hidden="true" />
              <AlertDescription>{error}</AlertDescription>
            </Alert>
          )}
        </div>
        <DialogFooter>
          <Button type="button" variant="outline" disabled={busy} onClick={() => handleClose(false)}>
            Cancel
          </Button>
          <Button
            type="button"
            variant={destructive ? "destructive" : "default"}
            disabled={busy || !reason.trim()}
            onClick={() => void handleConfirm()}
          >
            {confirmLabel}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}

export function Providers({ revision, reload }: { revision: number; reload: () => void }) {
  const { profile } = useSession();
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const canEdit = profile.role === "super_admin";

  return (
    <div className="space-y-4">
      <Data<ManagedProvider[] | { items: ManagedProvider[]; next_cursor: string | null }>
        path={`/admin/providers?limit=${pageSize}&offset=${page * pageSize}`}
        revision={revision}
      >
        {(data) => {
          const items = Array.isArray(data) ? data : data.items;
          const next = Array.isArray(data)
            ? items.length === pageSize
              ? String(page + 1)
              : null
            : data.next_cursor;
          const enabledCount = items.filter((item) => item.enabled).length;
          const readyCount = items.filter((item) => item.credential_status === "ready").length;

          return (
            <>
              <section aria-label="Provider summary" className="grid gap-4 sm:grid-cols-3">
                <Card size="sm" className="border-t-2 border-t-primary">
                  <CardHeader>
                    <CardDescription>Total providers</CardDescription>
                  </CardHeader>
                  <CardContent>
                    <p className="text-2xl font-semibold tracking-tight tabular-nums">{items.length}</p>
                    <p className="mt-1 text-xs text-muted-foreground">
                      {page > 0 ? `Page ${page + 1}` : "Configured upstream adapters"}
                    </p>
                  </CardContent>
                </Card>
                <Card size="sm" className="border-t-2 border-t-success">
                  <CardHeader>
                    <CardDescription>Enabled providers</CardDescription>
                  </CardHeader>
                  <CardContent>
                    <p className="text-2xl font-semibold tracking-tight tabular-nums">{enabledCount}</p>
                    <p className="mt-1 text-xs text-muted-foreground">
                      {items.length - enabledCount} disabled
                    </p>
                  </CardContent>
                </Card>
                <Card
                  size="sm"
                  className={`border-t-2 ${
                    items.length > 0 && readyCount === items.length ? "border-t-success" : "border-t-warning"
                  }`}
                >
                  <CardHeader>
                    <CardDescription>Ready credentials</CardDescription>
                  </CardHeader>
                  <CardContent>
                    <p className="text-2xl font-semibold tracking-tight tabular-nums">{readyCount}</p>
                    <p className="mt-1 text-xs text-muted-foreground">
                      {items.length - readyCount} without an eligible key
                    </p>
                  </CardContent>
                </Card>
              </section>

              <Card>
                <CardHeader className="border-b">
                  <CardTitle>Provider directory</CardTitle>
                  <CardDescription>
                    Inspect endpoints, credential readiness, and discovered models.
                  </CardDescription>
                  <CardAction>
                    {canEdit ? (
                      <Button
                        type="button"
                        onClick={() => {
                          setCreating(true);
                          setSelected(null);
                        }}
                      >
                        <Plus aria-hidden="true" />
                        Add provider
                      </Button>
                    ) : (
                      <Badge variant="outline">Super Admin required to edit</Badge>
                    )}
                  </CardAction>
                </CardHeader>
                <CardContent>
                  <DataTable<ManagedProvider>
                    caption="Provider records"
                    rows={items}
                    getRowKey={(item) => item.id}
                    emptyTitle="No providers configured"
                    emptyDescription={
                      canEdit
                        ? "Add an upstream provider to configure credentials and import models."
                        : "No upstream providers have been configured yet."
                    }
                    className="border-0 rounded-none"
                    tableClassName="[&_td]:align-middle [&_td]:whitespace-normal [&_td]:[overflow-wrap:anywhere]"
                    columns={[
                      {
                        id: "provider",
                        header: "Provider",
                        cell: (item) => (
                          <div className="min-w-0">
                            <p className="font-medium text-foreground">{item.display_name}</p>
                            <p className="font-mono text-xs text-muted-foreground">{item.id}</p>
                          </div>
                        ),
                      },
                      {
                        id: "protocol",
                        header: "Protocol",
                        cell: (item) => <span className="text-sm">{protocols[item.adapter]}</span>,
                      },
                      {
                        id: "status",
                        header: "Status",
                        cell: (item) => <ProviderStatusBadge enabled={item.enabled} />,
                      },
                      {
                        id: "credentials",
                        header: "Credentials",
                        cell: (item) => <CredentialReadinessBadge ready={item.credential_status === "ready"} />,
                      },
                      {
                        id: "action",
                        header: "Action",
                        align: "right",
                        cell: (item) => (
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            aria-expanded={selected === item.id}
                            onClick={() => {
                              setSelected(item.id);
                              setCreating(false);
                            }}
                          >
                            Open provider
                          </Button>
                        ),
                      },
                    ]}
                  />
                </CardContent>
                {(page > 0 || next) && (
                  <CardFooter className="justify-between">
                    <span className="text-xs text-muted-foreground">Page {page + 1}</span>
                    <div role="group" aria-label="Record pages" className="flex flex-wrap items-center gap-2">
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        disabled={page === 0}
                        onClick={() => setPage((current) => Math.max(0, current - 1))}
                      >
                        Previous
                      </Button>
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        disabled={!next}
                        onClick={() => setPage((current) => current + 1)}
                      >
                        Next
                      </Button>
                    </div>
                  </CardFooter>
                )}
              </Card>
            </>
          );
        }}
      </Data>

      {canEdit && (
        <ProviderDialog
          open={creating}
          onOpenChange={setCreating}
          saved={(id) => {
            setCreating(false);
            setSelected(id);
            reload();
          }}
        />
      )}

      <Sheet
        open={selected !== null}
        onOpenChange={(open) => {
          if (!open) setSelected(null);
        }}
      >
        <SheetContent side="right" className="w-full overflow-y-auto sm:max-w-2xl">
          {selected && (
            <Data<ManagedProvider> path={providerPath(selected)} revision={revision}>
              {(provider) => (
                <ProviderDetail
                  key={provider.id}
                  provider={provider}
                  canEdit={canEdit}
                  reload={reload}
                  close={() => setSelected(null)}
                />
              )}
            </Data>
          )}
        </SheetContent>
      </Sheet>
    </div>
  );
}

function ProviderDetail({
  provider,
  canEdit,
  close,
  reload,
}: {
  provider: ManagedProvider;
  canEdit: boolean;
  close: () => void;
  reload: () => void;
}) {
  const { api } = useSession();
  const [tab, setTab] = useState<"overview" | "credentials" | "discovery">("overview");
  const [editing, setEditing] = useState(false);
  const [confirmToggle, setConfirmToggle] = useState(false);
  const path = providerPath(provider.id);

  return (
    <div className="flex flex-col gap-4 pb-6">
      <SheetHeader className="border-b pr-12">
        <div className="flex flex-wrap items-center gap-2">
          <SheetTitle className="text-lg font-semibold [overflow-wrap:anywhere]">
            {provider.display_name}
          </SheetTitle>
          <ProviderStatusBadge enabled={provider.enabled} />
          <CredentialReadinessBadge ready={provider.credential_status === "ready"} />
        </div>
        <SheetDescription className="font-mono [overflow-wrap:anywhere]">
          {provider.id} · {protocols[provider.adapter]}
        </SheetDescription>
        <div className="pt-2">
          <Button type="button" variant="ghost" size="sm" onClick={close}>
            Close details
          </Button>
        </div>
      </SheetHeader>

      <div className="px-4">
        <Tabs
          value={tab}
          onValueChange={(value) => setTab(value as "overview" | "credentials" | "discovery")}
          className="gap-4"
        >
          <TabsList>
            <TabsTrigger value="overview">Overview</TabsTrigger>
            {canEdit && <TabsTrigger value="credentials">Credentials</TabsTrigger>}
            <TabsTrigger value="discovery">Discovery</TabsTrigger>
          </TabsList>

          <TabsContent value="overview" className="space-y-4">
            <Card size="sm">
              <CardHeader className="border-b">
                <CardTitle>Provider details</CardTitle>
                <CardDescription>Endpoint configuration and supported protocol capabilities.</CardDescription>
              </CardHeader>
              <CardContent>
                <dl className="grid min-w-0 gap-4 sm:grid-cols-2">
                  <div className="min-w-0">
                    <dt className="text-xs text-muted-foreground">Provider ID</dt>
                    <dd className="mt-0.5 font-mono text-sm font-medium [overflow-wrap:anywhere]">
                      {provider.id}
                    </dd>
                  </div>
                  <div className="min-w-0">
                    <dt className="text-xs text-muted-foreground">Protocol</dt>
                    <dd className="mt-0.5 text-sm font-medium">{protocols[provider.adapter]}</dd>
                  </div>
                  <div className="min-w-0">
                    <dt className="text-xs text-muted-foreground">Status</dt>
                    <dd className="mt-1">
                      <ProviderStatusBadge enabled={provider.enabled} />
                    </dd>
                  </div>
                  <div className="min-w-0">
                    <dt className="text-xs text-muted-foreground">Credentials</dt>
                    <dd className="mt-1">
                      <CredentialReadinessBadge ready={provider.credential_status === "ready"} />
                    </dd>
                  </div>
                  <div className="min-w-0 sm:col-span-2">
                    <dt className="text-xs text-muted-foreground">API base URL</dt>
                    <dd className="mt-0.5 font-mono text-sm font-medium [overflow-wrap:anywhere]">
                      {provider.base_url ?? "Unavailable"}
                    </dd>
                  </div>
                  {provider.adapter === "gemini" && (
                    <div className="min-w-0 sm:col-span-2">
                      <dt className="text-xs text-muted-foreground">Live WebSocket URL</dt>
                      <dd className="mt-0.5 font-mono text-sm font-medium [overflow-wrap:anywhere]">
                        {provider.live_url ?? "Unavailable"}
                      </dd>
                    </div>
                  )}
                  <div className="min-w-0 sm:col-span-2">
                    <dt className="text-xs text-muted-foreground">Protocol capabilities</dt>
                    <dd className="mt-1 flex flex-wrap gap-1.5">
                      {provider.capabilities.length ? (
                        provider.capabilities.map((capability) => (
                          <Badge key={capability} variant="secondary">
                            {capability.replaceAll("_", " ")}
                          </Badge>
                        ))
                      ) : (
                        <span className="text-sm text-muted-foreground">Unavailable</span>
                      )}
                    </dd>
                  </div>
                </dl>
              </CardContent>
              {canEdit && (
                <CardFooter className="justify-between">
                  <Button type="button" variant="outline" onClick={() => setEditing(true)}>
                    Configure provider
                  </Button>
                  <Button
                    type="button"
                    variant={provider.enabled ? "destructive" : "default"}
                    disabled={!provider.enabled && (!provider.base_url || provider.credential_status !== "ready")}
                    onClick={() => setConfirmToggle(true)}
                  >
                    {provider.enabled ? "Disable provider" : "Enable provider"}
                  </Button>
                </CardFooter>
              )}
            </Card>
          </TabsContent>

          {canEdit && (
            <TabsContent value="credentials">
              <Credentials provider={provider.id} reload={reload} />
            </TabsContent>
          )}

          <TabsContent value="discovery">
            <Discovery provider={provider} />
          </TabsContent>
        </Tabs>
      </div>

      {canEdit && (
        <>
          <ProviderDialog
            open={editing}
            onOpenChange={setEditing}
            provider={provider}
            saved={() => {
              setEditing(false);
              reload();
            }}
          />
          <ReasonedConfirmDialog
            open={confirmToggle}
            onOpenChange={setConfirmToggle}
            title={provider.enabled ? "Disable provider?" : "Enable provider?"}
            confirmLabel={provider.enabled ? "Disable provider" : "Enable provider"}
            destructive={provider.enabled}
            description={
              provider.enabled
                ? "Block new inference requests for all models from this provider."
                : "Allow this provider to serve eligible published models within its configured spend cap."
            }
            onConfirm={async (reason) => {
              const { adapter, display_name, base_url, live_url } = provider;
              await api.request(path, {
                method: "PUT",
                body: { reason, config: { adapter, display_name, base_url, live_url, enabled: !provider.enabled } },
              });
              reload();
            }}
          />
        </>
      )}
    </div>
  );
}

function ProviderDialog({
  open,
  onOpenChange,
  provider,
  saved,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  provider?: ManagedProvider;
  saved: (id: string) => void;
}) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-lg">
        <DialogHeader>
          <DialogTitle>{provider ? "Provider configuration" : "New provider"}</DialogTitle>
          <DialogDescription>
            {provider
              ? "Revoke existing credentials before changing an endpoint."
              : "New providers start disabled. Add credentials and verify the connection before enabling inference."}
          </DialogDescription>
        </DialogHeader>
        {open && (
          <ProviderDialogForm
            key={provider?.id ?? "new"}
            provider={provider}
            onClose={() => onOpenChange(false)}
            saved={saved}
          />
        )}
      </DialogContent>
    </Dialog>
  );
}

function ProviderDialogForm({
  provider,
  onClose,
  saved,
}: {
  provider?: ManagedProvider;
  onClose: () => void;
  saved: (id: string) => void;
}) {
  const { api } = useSession();
  const [id, setId] = useState(provider?.id ?? "");
  const [adapter, setAdapter] = useState<Protocol>(provider?.adapter ?? "openai-compatible");
  const [name, setName] = useState(provider?.display_name ?? "");
  const [base, setBase] = useState(provider?.base_url ?? "");
  const [live, setLive] = useState(provider?.live_url ?? "");
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  const fieldId = useId();

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (inFlight.current || !reason.trim()) return;
    inFlight.current = true;
    setBusy(true);
    setError("");
    try {
      const identifier = id.trim();
      if (!providerIdPattern.test(identifier)) {
        throw new TypeError("Use a stable provider ID with lowercase letters, numbers, hyphens, or underscores.");
      }
      await api.request(providerPath(identifier), {
        method: "PUT",
        body: {
          reason: reason.trim(),
          config: {
            adapter,
            display_name: required(name, "a display name"),
            enabled: provider?.enabled ?? false,
            base_url: endpoint(base, "https:"),
            live_url: adapter === "gemini" && live.trim() ? endpoint(live, "wss:") : null,
          },
        },
      });
      saved(identifier);
    } catch (failure) {
      setError(failure instanceof TypeError ? failure.message : apiMessage(failure));
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  };

  return (
    <form onSubmit={(event) => void handleSubmit(event)} className="space-y-4">
      <div className="grid gap-3 sm:grid-cols-2">
        {!provider && (
          <FormField id={`${fieldId}-id`} label="Provider ID" required>
            {(props) => (
              <Input
                {...props}
                value={id}
                maxLength={80}
                placeholder="openai-prod"
                onChange={(event) => setId(event.target.value)}
              />
            )}
          </FormField>
        )}
        <FormField id={`${fieldId}-name`} label="Display name" required>
          {(props) => (
            <Input
              {...props}
              value={name}
              maxLength={100}
              onChange={(event) => setName(event.target.value)}
            />
          )}
        </FormField>
        {!provider && (
          <FormField id={`${fieldId}-protocol`} label="Protocol" required>
            {(props) => (
              <NativeSelect
                {...props}
                className="w-full"
                value={adapter}
                onChange={(event) => setAdapter(event.target.value as Protocol)}
              >
                {Object.entries(protocols).map(([value, description]) => (
                  <NativeSelectOption key={value} value={value}>
                    {description}
                  </NativeSelectOption>
                ))}
              </NativeSelect>
            )}
          </FormField>
        )}
        <FormField
          id={`${fieldId}-endpoint`}
          label="HTTPS API base URL"
          required
          className={provider ? "sm:col-span-2" : undefined}
        >
          {(props) => (
            <Input
              {...props}
              type="url"
              value={base}
              maxLength={512}
              placeholder="https://provider.example/v1"
              spellCheck={false}
              onChange={(event) => setBase(event.target.value)}
            />
          )}
        </FormField>
        {adapter === "gemini" && (
          <FormField id={`${fieldId}-live`} label="Live WebSocket URL (optional)" className="sm:col-span-2">
            {(props) => (
              <Input
                {...props}
                type="url"
                value={live}
                maxLength={512}
                spellCheck={false}
                placeholder="wss://provider.example/ws/..."
                onChange={(event) => setLive(event.target.value)}
              />
            )}
          </FormField>
        )}
      </div>

      <FormField id={`${fieldId}-reason`} label="Reason" required>
        {(props) => (
          <Input
            {...props}
            maxLength={500}
            value={reason}
            placeholder="Document why this provider is being saved"
            onChange={(event) => setReason(event.target.value)}
          />
        )}
      </FormField>

      {busy && (
        <p role="status" className="text-xs text-muted-foreground">
          Working…
        </p>
      )}
      {error && (
        <Alert variant="destructive">
          <CircleAlert aria-hidden="true" />
          <AlertDescription>{error}</AlertDescription>
        </Alert>
      )}

      <DialogFooter>
        <Button type="button" variant="outline" disabled={busy} onClick={onClose}>
          Cancel
        </Button>
        <Button type="submit" disabled={busy || !reason.trim()}>
          Save provider
        </Button>
      </DialogFooter>
    </form>
  );
}

type CredentialAction =
  | { kind: "create" }
  | { kind: "edit"; credential: Credential }
  | { kind: "toggle"; credential: Credential }
  | { kind: "rotate"; credential: Credential }
  | { kind: "revoke"; credential: Credential }
  | { kind: "cleanup"; credential: Credential };

function Credentials({ provider, reload }: { provider: string; reload: () => void }) {
  const { api } = useSession();
  const [page, setPage] = useState(0);
  const [action, setAction] = useState<CredentialAction | null>(null);
  const path = providerPath(provider) + "/credentials";
  const password = useRef<HTMLInputElement | null>(null);
  const rotateKeyId = useId();

  const clearKey = useCallback(() => {
    if (password.current) password.current.value = "";
  }, []);

  const passwordRef = useCallback(
    (input: HTMLInputElement | null) => {
      if (input === null) clearKey();
      password.current = input;
    },
    [clearKey]
  );

  const submitRotate = async (target: string, reason: string) => {
    const input = password.current;
    if (!input || !/^[!-~]{8,4096}$/.test(input.value)) {
      throw new TypeError("Enter a provider API key of at least eight characters without spaces or line breaks.");
    }
    const key = input.value;
    try {
      await api.request(target + "/rotate", { method: "POST", body: { reason, key } });
      reload();
    } finally {
      input.value = "";
    }
  };

  return (
    <>
      <Card size="sm">
        <CardHeader className="border-b">
          <CardTitle>Credentials</CardTitle>
          <CardDescription>
            Write-only API keys ordered by priority. Keys are never displayed after submission.
          </CardDescription>
          <CardAction>
            <Button type="button" size="sm" onClick={() => setAction({ kind: "create" })}>
              <Plus aria-hidden="true" />
              Add credential
            </Button>
          </CardAction>
        </CardHeader>
        <CardContent>
          <Data<Credential[]> path={`${path}?limit=${pageSize}&offset=${page * pageSize}`}>
            {(credentials) => (
              <div className="space-y-3">
                {credentials.length ? (
                  <ul className="divide-y">
                    {credentials.map((credential) => (
                      <li key={credential.id} className="flex flex-wrap items-center justify-between gap-3 py-3 first:pt-0 last:pb-0">
                        <div className="min-w-0 space-y-1">
                          <div className="flex flex-wrap items-center gap-2">
                            <strong className="text-sm font-medium [overflow-wrap:anywhere]">
                              {credential.label}
                            </strong>
                            <CredentialStateBadge credential={credential} />
                          </div>
                          <p className="text-xs text-muted-foreground [overflow-wrap:anywhere]">
                            <span className="font-mono">{credential.masked}</span> · Priority {credential.priority}
                            {credential.requests_per_minute ? ` · ${credential.requests_per_minute} requests/min` : ""}
                            {credential.cooldown_until ? ` · Cooldown until ${date(credential.cooldown_until)}` : ""}
                          </p>
                          {credential.cleanup_pending && (
                            <p className="text-xs text-warning-foreground">Secret storage cleanup is pending.</p>
                          )}
                        </div>

                        {credential.revoked ? (
                          credential.cleanup_pending ? (
                            <Button
                              type="button"
                              variant="outline"
                              size="sm"
                              onClick={() => setAction({ kind: "cleanup", credential })}
                            >
                              Retry secret cleanup
                            </Button>
                          ) : null
                        ) : (
                          <DropdownMenu>
                            <DropdownMenuTrigger
                              render={
                                <Button
                                  type="button"
                                  variant="outline"
                                  size="icon-sm"
                                  aria-label={`Actions for ${credential.label}`}
                                />
                              }
                            >
                              <MoreHorizontal aria-hidden="true" />
                            </DropdownMenuTrigger>
                            <DropdownMenuContent align="end" className="w-48">
                              <DropdownMenuItem onClick={() => setAction({ kind: "edit", credential })}>
                                Edit credential
                              </DropdownMenuItem>
                              <DropdownMenuItem onClick={() => setAction({ kind: "toggle", credential })}>
                                {credential.enabled ? "Disable credential" : "Activate credential"}
                              </DropdownMenuItem>
                              <DropdownMenuItem onClick={() => setAction({ kind: "rotate", credential })}>
                                Rotate credential
                              </DropdownMenuItem>
                              <DropdownMenuSeparator />
                              <DropdownMenuItem
                                variant="destructive"
                                onClick={() => setAction({ kind: "revoke", credential })}
                              >
                                Revoke credential
                              </DropdownMenuItem>
                            </DropdownMenuContent>
                          </DropdownMenu>
                        )}
                      </li>
                    ))}
                  </ul>
                ) : (
                  <EmptyState
                    title={page ? "No more credentials." : "No credentials have been added."}
                    description={
                      page
                        ? "Return to the previous page to review credentials."
                        : "Add a credential to test this provider’s connection."
                    }
                  />
                )}
                {(page > 0 || credentials.length === pageSize) && (
                  <div className="flex flex-wrap gap-2 pt-2">
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      disabled={page === 0}
                      onClick={() => setPage(page - 1)}
                    >
                      Previous credentials
                    </Button>
                    <Button
                      type="button"
                      variant="outline"
                      size="sm"
                      disabled={credentials.length < pageSize}
                      onClick={() => setPage(page + 1)}
                    >
                      Next credentials
                    </Button>
                  </div>
                )}
              </div>
            )}
          </Data>
        </CardContent>
      </Card>

      <CredentialDialog
        open={action?.kind === "create" || action?.kind === "edit"}
        onOpenChange={(open) => {
          if (!open) setAction(null);
        }}
        path={
          action?.kind === "edit"
            ? path + "/" + encodeURIComponent(action.credential.id)
            : path
        }
        credential={action?.kind === "edit" ? action.credential : undefined}
        reload={() => {
          setAction(null);
          reload();
        }}
      />

      <ReasonedConfirmDialog
        open={action?.kind === "toggle"}
        onOpenChange={(open) => {
          if (!open) setAction(null);
        }}
        title={
          action?.kind === "toggle" && action.credential.enabled
            ? "Disable credential?"
            : "Activate credential?"
        }
        confirmLabel={
          action?.kind === "toggle" && action.credential.enabled
            ? "Disable credential"
            : "Activate credential"
        }
        description="Change whether new requests may select this key."
        onConfirm={async (reason) => {
          if (action?.kind !== "toggle") return;
          const target = path + "/" + encodeURIComponent(action.credential.id);
          await api.request(target, {
            method: "PATCH",
            body: { reason, enabled: !action.credential.enabled },
          });
          setAction(null);
          reload();
        }}
      />

      <ReasonedConfirmDialog
        open={action?.kind === "rotate"}
        onOpenChange={(open) => {
          if (!open) {
            clearKey();
            setAction(null);
          }
        }}
        title="Rotate credential"
        confirmLabel="Rotate credential"
        description="Replace this key with a new credential value for future requests."
        onCancel={clearKey}
        onConfirm={async (reason) => {
          if (action?.kind !== "rotate") return;
          const target = path + "/" + encodeURIComponent(action.credential.id);
          await submitRotate(target, reason);
          setAction(null);
        }}
      >
        <FormField id={rotateKeyId} label="Provider API key" required>
          {(props) => (
            <Input
              {...props}
              ref={passwordRef}
              type="password"
              autoComplete="new-password"
              maxLength={4096}
              autoCapitalize="none"
              spellCheck={false}
            />
          )}
        </FormField>
      </ReasonedConfirmDialog>

      <ReasonedConfirmDialog
        open={action?.kind === "revoke"}
        onOpenChange={(open) => {
          if (!open) setAction(null);
        }}
        title="Revoke credential?"
        confirmLabel="Revoke credential"
        destructive
        description="Permanently revoke this key for this provider."
        onConfirm={async (reason) => {
          if (action?.kind !== "revoke") return;
          const target = path + "/" + encodeURIComponent(action.credential.id);
          await api.request(target, { method: "DELETE", body: { reason } });
          setAction(null);
          reload();
        }}
      />

      <ReasonedConfirmDialog
        open={action?.kind === "cleanup"}
        onOpenChange={(open) => {
          if (!open) setAction(null);
        }}
        title="Retry secret cleanup?"
        confirmLabel="Retry secret cleanup"
        description="Retry removing this revoked key from secret storage."
        onConfirm={async (reason) => {
          if (action?.kind !== "cleanup") return;
          const target = path + "/" + encodeURIComponent(action.credential.id);
          await api.request(target, { method: "DELETE", body: { reason } });
          setAction(null);
          reload();
        }}
      />
    </>
  );
}

function CredentialDialog({
  open,
  onOpenChange,
  path,
  credential,
  reload,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  path: string;
  credential?: Credential;
  reload: () => void;
}) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-lg">
        <DialogHeader>
          <DialogTitle>{credential ? "Edit credential" : "Add credential"}</DialogTitle>
          <DialogDescription>
            {credential
              ? "Update this key’s label, selection priority, and rate limit."
              : "Store this key securely for the selected provider."}
          </DialogDescription>
        </DialogHeader>
        {open && (
          <CredentialDialogForm
            key={credential?.id ?? "new"}
            path={path}
            credential={credential}
            onClose={() => onOpenChange(false)}
            reload={reload}
          />
        )}
      </DialogContent>
    </Dialog>
  );
}

function CredentialDialogForm({
  path,
  credential,
  onClose,
  reload,
}: {
  path: string;
  credential?: Credential;
  onClose: () => void;
  reload: () => void;
}) {
  const { api } = useSession();
  const [name, setName] = useState(credential?.label ?? "");
  const [order, setOrder] = useState(String(credential?.priority ?? 100));
  const [limit, setLimit] = useState(String(credential?.requests_per_minute ?? ""));
  const [enabled, setEnabled] = useState(true);
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  const password = useRef<HTMLInputElement | null>(null);
  const fieldId = useId();

  const clearKey = useCallback(() => {
    if (password.current) password.current.value = "";
  }, []);

  const passwordRef = useCallback(
    (input: HTMLInputElement | null) => {
      if (input === null) clearKey();
      password.current = input;
    },
    [clearKey]
  );

  const handleClose = () => {
    if (busy) return;
    clearKey();
    onClose();
  };

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (inFlight.current || !reason.trim()) return;
    inFlight.current = true;
    setBusy(true);
    setError("");
    try {
      const metadata = {
        label: required(name, "a credential label"),
        priority: credentialNumber(order, 0, 1000, "priority"),
        requests_per_minute: limit ? credentialNumber(limit, 1, 100_000, "requests per minute") : null,
      };
      if (credential) {
        await api.request(path, { method: "PATCH", body: { reason: reason.trim(), ...metadata } });
      } else {
        const input = password.current;
        if (!input || !/^[!-~]{8,4096}$/.test(input.value)) {
          throw new TypeError("Enter a provider API key of at least eight characters without spaces or line breaks.");
        }
        const key = input.value;
        try {
          await api.request(path, {
            method: "POST",
            body: { reason: reason.trim(), enabled, ...metadata, key },
          });
        } finally {
          input.value = "";
        }
      }
      reload();
    } catch (failure) {
      setError(failure instanceof TypeError ? failure.message : apiMessage(failure));
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  };

  return (
    <form onSubmit={(event) => void handleSubmit(event)} className="space-y-4">
      <div className="grid gap-3 sm:grid-cols-2">
        <FormField id={`${fieldId}-label`} label="Credential label" required className="sm:col-span-2">
          {(props) => (
            <Input
              {...props}
              value={name}
              maxLength={100}
              onChange={(event) => setName(event.target.value)}
            />
          )}
        </FormField>
        <FormField id={`${fieldId}-priority`} label="Priority (lower is preferred)" required>
          {(props) => (
            <Input
              {...props}
              inputMode="numeric"
              value={order}
              onChange={(event) => setOrder(event.target.value)}
            />
          )}
        </FormField>
        <FormField id={`${fieldId}-rpm`} label="Requests per minute (optional)">
          {(props) => (
            <Input
              {...props}
              inputMode="numeric"
              value={limit}
              onChange={(event) => setLimit(event.target.value)}
            />
          )}
        </FormField>
      </div>

      {!credential && (
        <>
          <FormField id={`${fieldId}-key`} label="Provider API key" required>
            {(props) => (
              <Input
                {...props}
                ref={passwordRef}
                type="password"
                autoComplete="new-password"
                maxLength={4096}
                autoCapitalize="none"
                spellCheck={false}
              />
            )}
          </FormField>
          <FieldLabel className="min-h-10">
            <Checkbox checked={enabled} onCheckedChange={(next) => setEnabled(Boolean(next))} />
            Activate immediately
          </FieldLabel>
        </>
      )}

      <FormField id={`${fieldId}-reason`} label="Reason" required>
        {(props) => (
          <Input
            {...props}
            maxLength={500}
            value={reason}
            placeholder="Document why this credential is being updated"
            onChange={(event) => setReason(event.target.value)}
          />
        )}
      </FormField>

      {busy && (
        <p role="status" className="text-xs text-muted-foreground">
          Working…
        </p>
      )}
      {error && (
        <Alert variant="destructive">
          <CircleAlert aria-hidden="true" />
          <AlertDescription>{error}</AlertDescription>
        </Alert>
      )}

      <DialogFooter>
        <Button type="button" variant="outline" disabled={busy} onClick={handleClose}>
          Cancel
        </Button>
        <Button type="submit" disabled={busy || !reason.trim()}>
          {credential ? "Save credential" : "Add credential"}
        </Button>
      </DialogFooter>
    </form>
  );
}

function Discovery({ provider }: { provider: ManagedProvider }) {
  const { api } = useSession();
  const [page, setPage] = useState<DiscoveryPage>();
  const [selection, setSelection] = useState<ImportModel[]>([]);
  const [importing, setImporting] = useState(false);
  const [probe, setProbe] = useState("");
  const [notice, setNotice] = useState("");
  const [failure, setFailure] = useState("");
  const [busy, setBusy] = useState(false);
  const pending = useRef<AbortController | null>(null);
  const fieldId = useId();
  const path = providerPath(provider.id);
  const ready = !!provider.base_url && provider.credential_status === "ready";
  useEffect(() => () => pending.current?.abort(), []);

  async function run(task: (signal: AbortSignal) => Promise<void>) {
    if (pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setFailure("");
    setBusy(true);
    try {
      await task(controller.signal);
    } catch (error) {
      if (!controller.signal.aborted) setFailure(apiMessage(error));
    } finally {
      pending.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }

  function fetchModels(cursor?: string) {
    return run(async (signal) => {
      const result = await api.request<DiscoveryPage>(path + "/discover", {
        method: "POST",
        signal,
        body: { cursor, limit: importLimit },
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

  return (
    <>
      <Card size="sm">
        <CardHeader className="border-b">
          <CardTitle>Connection and model discovery</CardTitle>
          <CardDescription>
            Verify upstream connectivity and import discovered models as unpublished drafts.
          </CardDescription>
          <CardAction className="flex flex-wrap gap-2">
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={!ready || busy}
              onClick={() =>
                void run(async (signal) => {
                  setProbe("");
                  const result = await api.request<{ status: string; count: number }>(path + "/test-connection", {
                    method: "POST",
                    signal,
                  });
                  if (!signal.aborted) {
                    setProbe(
                      result.status === "ok"
                        ? `Connection verified. ${result.count} models returned.`
                        : "The provider could not be verified."
                    );
                  }
                })
              }
            >
              Test connection
            </Button>
            <Button type="button" size="sm" disabled={!ready || busy} onClick={() => void fetchModels()}>
              Fetch models
            </Button>
          </CardAction>
        </CardHeader>

        <CardContent className="space-y-4">
          {!ready && (
            <p className="text-sm text-muted-foreground">
              Configure an endpoint and activate a credential to connect.
            </p>
          )}
          {busy && (
            <p role="status" className="text-sm text-muted-foreground">
              Contacting provider…
            </p>
          )}
          {probe && (
            <Alert role="status">
              <AlertDescription>{probe}</AlertDescription>
            </Alert>
          )}
          {failure && (
            <Alert variant="destructive">
              <CircleAlert aria-hidden="true" />
              <AlertDescription>{failure}</AlertDescription>
            </Alert>
          )}
          {notice && (
            <Alert role="status">
              <AlertDescription>
                {notice}{" "}
                <Link href="/admin/models" className="font-medium text-primary underline underline-offset-4">
                  Open model catalogue
                </Link>
              </AlertDescription>
            </Alert>
          )}

          {page && (
            <div className="space-y-3">
              {page.models.length ? (
                <fieldset className="space-y-2">
                  <legend className="text-sm font-medium">Models returned by the provider</legend>
                  <ul className="divide-y rounded-lg border">
                    {page.models.map((model) => {
                      const checked = selection.some((item) => item.upstream_id === model.upstream_id);
                      return (
                        <li key={model.upstream_id} className="px-3 py-1">
                          <FieldLabel className="min-h-11 w-full items-center gap-3">
                            <Checkbox
                              checked={checked}
                              disabled={busy || (!checked && selection.length >= importLimit)}
                              onCheckedChange={(next) => choose(model, Boolean(next))}
                            />
                            <span className="min-w-0 [overflow-wrap:anywhere]">
                              {model.display_name}
                              <small className="block font-mono font-normal text-muted-foreground">
                                {model.upstream_id}
                              </small>
                            </span>
                          </FieldLabel>
                        </li>
                      );
                    })}
                  </ul>
                </fieldset>
              ) : (
                <EmptyState
                  title="This page returned no models."
                  description="You can add a model manually in the model catalogue."
                />
              )}

              <div className="flex flex-wrap items-center justify-between gap-2">
                {page.next_cursor ? (
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    disabled={!ready || busy}
                    onClick={() => void fetchModels(page.next_cursor ?? undefined)}
                  >
                    Next models
                  </Button>
                ) : (
                  <span />
                )}
                {!!selection.length && (
                  <Button type="button" size="sm" disabled={busy} onClick={() => setImporting(true)}>
                    Import selected ({selection.length})
                  </Button>
                )}
              </div>
            </div>
          )}
        </CardContent>
      </Card>

      <ReasonedConfirmDialog
        open={importing}
        onOpenChange={setImporting}
        title={`Import selected (${selection.length})`}
        confirmLabel={`Import selected (${selection.length})`}
        description="Import these models as unpublished drafts. Configure capabilities, limits, and pricing in the model catalogue."
        onConfirm={async (reason) => {
          const ids = selection.map((item) => item.id.trim());
          if (ids.some((id) => !providerIdPattern.test(id)) || new Set(ids).size !== ids.length) {
            throw new TypeError(
              "Enter a distinct public model ID for each selected model using lowercase letters, numbers, hyphens, or underscores."
            );
          }
          const imported = await api.request<{ id: string }[]>(path + "/import", {
            method: "POST",
            body: { reason, models: selection.map((item, index) => ({ ...item, id: ids[index] })) },
          });
          setSelection([]);
          setNotice(
            imported.length
              ? `Imported ${imported.map(({ id }) => id).join(", ")}.`
              : "The selected models already exist."
          );
        }}
      >
        <div className="max-h-60 space-y-3 overflow-y-auto pr-1">
          {selection.map((item, index) => (
            <FormField
              key={item.upstream_id}
              id={`${fieldId}-import-${index}`}
              label={`Public model ID for ${item.upstream_id}`}
              required
            >
              {(props) => (
                <Input
                  {...props}
                  value={item.id}
                  maxLength={80}
                  onChange={(event) => {
                    const id = event.target.value;
                    setSelection((previous) =>
                      previous.map((model) => (model.upstream_id === item.upstream_id ? { ...model, id } : model))
                    );
                  }}
                />
              )}
            </FormField>
          ))}
        </div>
      </ReasonedConfirmDialog>
    </>
  );
}
