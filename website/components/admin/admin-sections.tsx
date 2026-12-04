"use client";

import { MockWaterfall } from "@/components/dashboard/mock-waterfall";
import * as React from "react";
import Link from "next/link";
import { ArrowRight, LockKeyhole, Plus, Search } from "lucide-react";

import { AdminDataBoundary, AdminField, AdminConfirmation, AdminPageHeading, AdminPagination, AdminTable, formatAdminCurrency, formatAdminNumber, formatAdminTimestamp, inputClassName, selectClassName, StatusBadge, textAreaClassName, useAdminData, usePagedRows } from "./admin-ui";
import { useAdmin } from "./admin-provider";
import type { AdminAuditEntry, AdminFeatureFlag, AdminModel, AdminPrice, AdminProvider, AdminSetting, AdminStatus, ModelCapability, ModelState, PriceUnit } from "@/lib/admin-mock";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { EmptyState, ErrorState, LoadingState } from "@/components/patterns/state-view";

const CAPABILITIES: ModelCapability[] = ["chat", "live_voice", "image"];

function SearchBox({ id, label, value, onChange, placeholder }: {
  id: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  placeholder: string;
}) {
  return (
    <div className="min-w-0 flex-1">
      <label htmlFor={id} className="mb-1.5 block text-xs font-medium text-muted-foreground">{label}</label>
      <div className="relative">
        <Search className="pointer-events-none absolute top-1/2 left-2.5 size-4 -translate-y-1/2 text-muted-foreground" aria-hidden="true" />
        <input id={id} value={value} onChange={(event) => onChange(event.target.value)} placeholder={placeholder} className={`${inputClassName} pl-8`} />
      </div>
    </div>
  );
}

function UserDirectory({ users }: { users: import("@/lib/admin-mock").AdminUser[] }) {
  const { service, role, mutate } = useAdmin();
  const [search, setSearch] = React.useState("");
  const [status, setStatus] = React.useState<"all" | AdminStatus>("all");
  const [selectedId, setSelectedId] = React.useState<string | null>(null);
  const [pending, setPending] = React.useState<{ id: string; status: AdminStatus; name: string } | null>(null);
  const { page, setPage, pageCount, visibleRows } = usePagedRows(users.filter((user) => {
    const matchesText = `${user.name} ${user.email} ${user.id}`.toLowerCase().includes(search.toLowerCase());
    return matchesText && (status === "all" || user.status === status);
  }), 4);
  const filtered = users.filter((user) =>
    `${user.name} ${user.email} ${user.id}`.toLowerCase().includes(search.toLowerCase()) &&
    (status === "all" || user.status === status)
  );
  const selected = users.find((user) => user.id === selectedId);

  return (
    <div className="space-y-5">
      <AdminPageHeading title="Users" description="Search mock accounts, inspect account-level summary data and rehearse a confirmed suspend or reactivate action." />
      <section aria-label="User filters" className="flex flex-col gap-3 border border-border bg-card p-3 sm:flex-row sm:items-end">
        <SearchBox id="admin-user-search" label="Search users" value={search} onChange={(value) => { setSearch(value); setPage(1); }} placeholder="Name, email or account ID" />
        <div className="w-full sm:w-44">
          <label htmlFor="admin-user-status" className="mb-1.5 block text-xs font-medium text-muted-foreground">Account status</label>
          <select id="admin-user-status" className={selectClassName} value={status} onChange={(event) => { setStatus(event.target.value as typeof status); setPage(1); }}>
            <option value="all">All accounts</option><option value="active">Active</option><option value="suspended">Suspended</option>
          </select>
        </div>
        {(search || status !== "all") && <Button type="button" variant="outline" size="sm" onClick={() => { setSearch(""); setStatus("all"); setPage(1); }}>Clear filters</Button>}
      </section>
      {filtered.length === 0 ? <EmptyState title="No users match these filters" description="Try another search or account status." /> : (
        <div className="space-y-3">
          <AdminTable caption="Searchable mock user accounts" columns={["Account", "Plan", "Status", "Credits", "Requests", "Joined", "Actions"]}>
            {visibleRows.map((user) => (
              <tr key={user.id} className="border-b border-border last:border-0">
                <td className="min-w-44 px-3 py-3">
                  <button type="button" className="text-left focus-visible:outline-2 focus-visible:outline-ring" aria-expanded={selectedId === user.id} onClick={() => setSelectedId(selectedId === user.id ? null : user.id)}>
                    <span className="block text-sm font-medium underline decoration-border underline-offset-2">{user.name}</span>
                    <span className="mt-0.5 block text-xs text-muted-foreground">{user.email}</span>
                  </button>
                </td>
                <td className="px-3 py-3 text-xs">{user.plan}</td>
                <td className="px-3 py-3"><StatusBadge>{user.status}</StatusBadge></td>
                <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(user.credits)}</td>
                <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(user.requests)}</td>
                <td className="whitespace-nowrap px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(user.joinedAt)}</td>
                <td className="px-3 py-3">
                  <Button type="button" size="sm" variant={user.status === "active" ? "destructive" : "outline"} onClick={() => setPending({ id: user.id, status: user.status === "active" ? "suspended" : "active", name: user.name })}>
                    {user.status === "active" ? "Suspend" : "Reactivate"}
                  </Button>
                </td>
              </tr>
            ))}
          </AdminTable>
          <AdminPagination page={page} setPage={setPage} pageCount={pageCount} itemCount={filtered.length} />
          {selected && (
            <aside aria-label={`Details for ${selected.name}`} className="grid gap-3 border-l-2 border-primary bg-muted/20 p-4 sm:grid-cols-2 lg:grid-cols-4">
              <div><p className="text-xs text-muted-foreground">Account</p><p className="mt-1 text-sm font-medium">{selected.name}</p></div>
              <div><p className="text-xs text-muted-foreground">Account ID</p><p className="mt-1 break-all font-mono text-xs">{selected.id}</p></div>
              <div><p className="text-xs text-muted-foreground">Credits available</p><p className="mt-1 text-sm tabular-nums">{formatAdminNumber(selected.credits)}</p></div>
              <div><p className="text-xs text-muted-foreground">Preview note</p><p className="mt-1 text-xs text-muted-foreground">Mock summary only; no private content or account credentials.</p></div>
            </aside>
          )}
        </div>
      )}
      <AdminConfirmation
        open={pending !== null}
        title={`${pending?.status === "suspended" ? "Suspend" : "Reactivate"} mock account?`}
        description={`${pending?.name ?? "This account"} will be changed only in this local preview. The action will be added to the mock audit log.`}
        confirmLabel={pending?.status === "suspended" ? "Suspend account" : "Reactivate account"}
        destructive={pending?.status === "suspended"}
        onCancel={() => setPending(null)}
        onConfirm={async () => {
          if (!pending) return;
          await mutate(service.setUserStatus(pending.id, pending.status, role), `Mock account ${pending.status}.`);
        }}
      />
    </div>
  );
}

function ProviderDirectory({ providers }: { providers: AdminProvider[] }) {
  const { service, role, mutate } = useAdmin();
  const [pending, setPending] = React.useState<{ provider: AdminProvider; enabled: boolean } | null>(null);
  return (
    <div className="space-y-5">
      <AdminPageHeading title="Providers" description="Review connection state, daily summary metrics, model associations and safe secret-reference labels. No credential material is available in this mock." />
      <div className="grid gap-3">
        {providers.map((provider) => {
          return (
            <article key={provider.id} className="grid min-w-0 gap-4 border border-border bg-card p-4 md:grid-cols-[1.3fr_1fr_0.9fr_auto] md:items-center">
              <div className="min-w-0">
                <div className="flex flex-wrap items-center gap-2">
                  <h3 className="text-base font-semibold">{provider.name}</h3>
                  <StatusBadge>{provider.enabled ? provider.health : "disabled"}</StatusBadge>
                </div>
                <p className="mt-1 text-sm text-muted-foreground">{provider.summary}</p>
                <p className="mt-2 text-xs text-muted-foreground">Models: {provider.modelIds.length ? provider.modelIds.map((id) => (
                  <Link key={id} href={`/admin/models?search=${encodeURIComponent(id)}`} className="mr-2 inline-flex items-center gap-1 text-primary underline underline-offset-2">{id}<ArrowRight className="size-3" aria-hidden="true" /></Link>
                )) : "No linked models"}</p>
              </div>
              <div className="grid grid-cols-2 gap-3 text-sm">
                <div><p className="text-xs text-muted-foreground">Requests today</p><p className="mt-1 font-medium tabular-nums">{formatAdminNumber(provider.requestsToday)}</p></div>
                <div><p className="text-xs text-muted-foreground">Spend today</p><p className="mt-1 font-medium tabular-nums">{formatAdminCurrency(provider.spendToday)}</p></div>
              </div>
              <div className="min-w-0 border-l border-border pl-3">
                <p className="text-xs font-medium">Secret reference · metadata only</p>
                <code className="mt-1 block break-all text-xs text-muted-foreground">{provider.secretReference}</code>
                <p className="mt-1 text-[11px] text-muted-foreground">No secret value is stored or displayed.</p>
              </div>
              <Button type="button" variant={provider.enabled ? "outline" : "default"} onClick={() => setPending({ provider, enabled: !provider.enabled })}>
                {provider.enabled ? "Disable provider" : "Enable provider"}
              </Button>
            </article>
          );
        })}
      </div>
      <AdminConfirmation
        open={pending !== null}
        title={`${pending?.enabled ? "Enable" : "Disable"} ${pending?.provider.name ?? "provider"}?`}
        description="This confirmation changes only the local provider fixture and records a mock audit event. It will not connect to or configure a real provider."
        confirmLabel={`${pending?.enabled ? "Enable" : "Disable"} mock provider`}
        destructive={!pending?.enabled}
        onCancel={() => setPending(null)}
        onConfirm={async () => {
          if (!pending) return;
          await mutate(service.setProviderEnabled(pending.provider.id, pending.enabled, role), `Mock provider ${pending.enabled ? "enabled" : "disabled"}.`);
        }}
      />
    </div>
  );
}

export function AdminUsers() {
  const query = useAdminData("users");
  return <AdminDataBoundary query={query} label="mock users" emptyTitle="No user fixtures" emptyDescription="The selected mock data scenario contains no user accounts.">{(users) => <UserDirectory users={users} />}</AdminDataBoundary>;
}

export function AdminProviders() {
  const query = useAdminData("providers");
  return <AdminDataBoundary query={query} label="mock providers" emptyTitle="No provider fixtures" emptyDescription="The selected mock data scenario contains no provider records.">{(providers) => <ProviderDirectory providers={providers} />}</AdminDataBoundary>;
}

function ModelDirectory({ models, providers }: { models: AdminModel[]; providers: AdminProvider[] }) {
  const { service, role, mutate } = useAdmin();
  const blankModel = (): AdminModel => ({
    id: "",
    name: "",
    providerId: providers[0]?.id ?? "",
    capabilities: ["chat"],
    status: "active",
    creditsPerRequest: 1,
  });
  const [draft, setDraft] = React.useState<AdminModel>(blankModel);
  const [editing, setEditing] = React.useState<string | null>(null);
  const [formError, setFormError] = React.useState("");
  const [pendingSave, setPendingSave] = React.useState(false);
  const [pendingStatus, setPendingStatus] = React.useState<{ id: string; name: string; status: ModelState } | null>(null);
  const [search, setSearch] = React.useState("");
  const [providerFilter, setProviderFilter] = React.useState("all");
  const [capabilityFilter, setCapabilityFilter] = React.useState("all");
  const [statusFilter, setStatusFilter] = React.useState("all");

  const filtered = models.filter((model) => {
    const text = `${model.id} ${model.name}`.toLowerCase().includes(search.toLowerCase());
    return text &&
      (providerFilter === "all" || model.providerId === providerFilter) &&
      (capabilityFilter === "all" || model.capabilities.includes(capabilityFilter as ModelCapability)) &&
      (statusFilter === "all" || model.status === statusFilter);
  });

  const edit = (model: AdminModel) => {
    setEditing(model.id);
    setDraft({ ...model, capabilities: [...model.capabilities] });
    setFormError("");
  };
  const toggleCapability = (capability: ModelCapability) => {
    setDraft((current) => ({
      ...current,
      capabilities: current.capabilities.includes(capability)
        ? current.capabilities.filter((item) => item !== capability)
        : [...current.capabilities, capability],
    }));
  };
  const submit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const id = (editing ?? draft.id.trim().toLowerCase());
    if (!/^[a-z0-9][a-z0-9-]{2,63}$/.test(id)) return setFormError("Use a unique model ID with 3–64 lowercase letters, numbers, or hyphens.");
    if (draft.name.trim().length < 3) return setFormError("Enter a model name with at least 3 characters.");
    if (!draft.providerId) return setFormError("Select a provider.");
    if (!draft.capabilities.length) return setFormError("Choose at least one capability.");
    if (!Number.isFinite(draft.creditsPerRequest) || draft.creditsPerRequest <= 0) return setFormError("Credits per request must be greater than zero.");
    setFormError("");
    setDraft({ ...draft, id });
    setPendingSave(true);
  };
  const save = async () => {
    const result = await mutate(service.saveModel({ ...draft, id: editing ?? draft.id, name: draft.name.trim() }, role), `Mock model ${editing ? "updated" : "created"}.`);
    if (result.ok) {
      setEditing(null);
      setDraft(blankModel());
    }
  };

  return (
    <div className="space-y-5">
      <AdminPageHeading title="Model catalogue" description="Search, filter, edit and rehearse validated model state changes against the local catalogue." />
      <form onSubmit={submit} className="space-y-4 border border-border bg-card p-4 sm:p-5" noValidate>
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h3 className="text-sm font-semibold">{editing ? "Edit model" : "Add a mock model"}</h3>
            <p className="mt-1 text-xs text-muted-foreground">Changes are local to this preview and are audited.</p>
          </div>
          {editing && <Button type="button" variant="outline" size="sm" onClick={() => { setEditing(null); setDraft(blankModel()); setFormError(""); }}>Cancel edit</Button>}
        </div>
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <AdminField id="model-id" label="Model ID">
            <input id="model-id" className={inputClassName} value={editing ?? draft.id} disabled={Boolean(editing)} placeholder="provider-model-id" onChange={(event) => setDraft({ ...draft, id: event.target.value })} />
          </AdminField>
          <AdminField id="model-name" label="Display name">
            <input id="model-name" className={inputClassName} value={draft.name} onChange={(event) => setDraft({ ...draft, name: event.target.value })} placeholder="Example model" />
          </AdminField>
          <AdminField id="model-provider" label="Provider">
            <select id="model-provider" className={selectClassName} value={draft.providerId} onChange={(event) => setDraft({ ...draft, providerId: event.target.value })}>
              {providers.map((provider) => <option key={provider.id} value={provider.id}>{provider.name}</option>)}
            </select>
          </AdminField>
          <AdminField id="model-credit-price" label="Credits per request">
            <input id="model-credit-price" className={inputClassName} inputMode="decimal" type="number" min="0.001" max="10000" step="0.001" value={draft.creditsPerRequest} onChange={(event) => setDraft({ ...draft, creditsPerRequest: Number(event.target.value) })} />
          </AdminField>
        </div>
        <fieldset className="space-y-2">
          <legend className="text-sm font-medium">Capabilities</legend>
          <div className="flex flex-wrap gap-x-5 gap-y-2">
            {CAPABILITIES.map((capability) => (
              <label key={capability} className="inline-flex items-center gap-2 text-sm">
                <input type="checkbox" checked={draft.capabilities.includes(capability)} onChange={() => toggleCapability(capability)} className="size-4 accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring" />
                {capability.replace("_", " ")}
              </label>
            ))}
          </div>
        </fieldset>
        <div className="flex flex-wrap items-end gap-3">
          <AdminField id="model-form-status" label="Catalogue state">
            <select id="model-form-status" className={selectClassName} value={draft.status} onChange={(event) => setDraft({ ...draft, status: event.target.value as ModelState })}>
              <option value="active">Active</option><option value="degraded">Degraded</option><option value="disabled">Disabled</option>
            </select>
          </AdminField>
          <Button type="submit"><Plus className="size-4" aria-hidden="true" />{editing ? "Review model edit" : "Review new model"}</Button>
          {formError && <p role="alert" className="text-sm font-medium text-destructive">{formError}</p>}
        </div>
      </form>

      <section className="space-y-3">
        <div className="flex flex-col gap-3 border border-border bg-muted/20 p-3 lg:flex-row lg:items-end">
          <SearchBox id="admin-model-search" label="Search models" value={search} onChange={setSearch} placeholder="Model name or ID" />
          <div className="grid grid-cols-2 gap-3 sm:flex">
            <FilterSelect id="admin-model-provider" label="Provider" value={providerFilter} onChange={setProviderFilter} options={[["all", "All providers"], ...providers.map((item) => [item.id, item.name] as [string, string])]} />
            <FilterSelect id="admin-model-capability" label="Capability" value={capabilityFilter} onChange={setCapabilityFilter} options={[["all", "All capabilities"], ...CAPABILITIES.map((item) => [item, item.replace("_", " ")] as [string, string])]} />
            <FilterSelect id="admin-model-status" label="Status" value={statusFilter} onChange={setStatusFilter} options={[["all", "All states"], ["active", "Active"], ["degraded", "Degraded"], ["disabled", "Disabled"]]} />
          </div>
        </div>
        {filtered.length === 0 ? <EmptyState title="No models match your filters" description="Adjust the search or filters to see model fixtures." /> : (
          <AdminTable caption="Filterable mock model catalogue" columns={["Model", "Provider", "Capabilities", "Credits / request", "Status", "Actions"]}>
            {filtered.map((model) => (
              <tr key={model.id} className="border-b border-border last:border-0">
                <td className="px-3 py-3"><p className="text-sm font-medium">{model.name}</p><p className="font-mono text-xs text-muted-foreground">{model.id}</p></td>
                <td className="px-3 py-3 text-sm">{providers.find((provider) => provider.id === model.providerId)?.name ?? "Unknown provider"}</td>
                <td className="px-3 py-3 text-xs capitalize">{model.capabilities.map((value) => value.replace("_", " ")).join(", ")}</td>
                <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(model.creditsPerRequest, 3)}</td>
                <td className="px-3 py-3"><StatusBadge>{model.status}</StatusBadge></td>
                <td className="space-y-2 px-3 py-3">
                  <Button type="button" variant="outline" size="sm" onClick={() => edit(model)}>Edit</Button>
                  <label className="block">
                    <span className="sr-only">Set status for {model.name}</span>
                    <select className={`${selectClassName} min-w-32`} value={model.status} onChange={(event) => setPendingStatus({ id: model.id, name: model.name, status: event.target.value as ModelState })}>
                      <option value="active">Active</option><option value="degraded">Degraded</option><option value="disabled">Disabled</option>
                    </select>
                  </label>
                </td>
              </tr>
            ))}
          </AdminTable>
        )}
      </section>

      <AdminConfirmation open={pendingSave} title={`${editing ? "Save changes to" : "Create"} ${draft.name || "model"}?`} description="Confirm to update the deterministic mock catalogue and append a local audit event. No provider API will be called." confirmLabel="Confirm model change" onCancel={() => setPendingSave(false)} onConfirm={save} />
      <AdminConfirmation open={pendingStatus !== null} title={`Change ${pendingStatus?.name ?? "model"} status?`} description={`Set its local catalogue state to ${pendingStatus?.status ?? "the selected state"}. A mock audit entry will be created.`} confirmLabel="Confirm status change" onCancel={() => setPendingStatus(null)} onConfirm={async () => {
        if (!pendingStatus) return;
        await mutate(service.setModelStatus(pendingStatus.id, pendingStatus.status, role), "Mock model status changed.");
      }} />
    </div>
  );
}

function FilterSelect({ id, label, value, onChange, options }: {
  id: string;
  label: string;
  value: string;
  onChange: (value: string) => void;
  options: Array<[string, string]>;
}) {
  return (
    <div className="min-w-32 space-y-1.5">
      <label htmlFor={id} className="block text-xs font-medium text-muted-foreground">{label}</label>
      <select id={id} className={selectClassName} value={value} onChange={(event) => onChange(event.target.value)}>
        {options.map(([optionValue, text]) => <option key={optionValue} value={optionValue}>{text}</option>)}
      </select>
    </div>
  );
}

export function AdminModels() {
  const models = useAdminData("models");
  const providers = useAdminData("providers");
  return (
    <AdminDataBoundary query={models} label="model catalogue" emptyTitle="No model fixtures" emptyDescription="The selected scenario contains no catalogue entries.">
      {(modelItems) => <AdminDataBoundary query={providers} label="provider references" emptyTitle="No providers configured" emptyDescription="Create a provider fixture before adding a model.">{(providerItems) => <ModelDirectory models={modelItems} providers={providerItems} />}</AdminDataBoundary>}
    </AdminDataBoundary>
  );
}

function PricingDirectory({ prices, models }: { prices: AdminPrice[]; models: AdminModel[] }) {
  const { service, role, mutate } = useAdmin();
  const blankPrice = (): AdminPrice => ({
    id: "",
    modelId: models[0]?.id ?? "",
    version: "v1.1",
    capability: models[0]?.capabilities[0] ?? "chat",
    credits: 1,
    unit: "1K tokens",
    status: "scheduled",
    effectiveAt: "2026-12-10",
  });
  const [draft, setDraft] = React.useState<AdminPrice>(blankPrice);
  const [editing, setEditing] = React.useState<string | null>(null);
  const [formError, setFormError] = React.useState("");
  const [pendingSave, setPendingSave] = React.useState(false);
  const [modelFilter, setModelFilter] = React.useState("all");
  const [statusFilter, setStatusFilter] = React.useState("all");
  const [search, setSearch] = React.useState("");
  const modelOptions = models.find((model) => model.id === draft.modelId)?.capabilities ?? [];
  const filtered = prices.filter((price) => {
    const model = models.find((item) => item.id === price.modelId);
    return (modelFilter === "all" || price.modelId === modelFilter) &&
      (statusFilter === "all" || price.status === statusFilter) &&
      `${price.version} ${model?.name ?? price.modelId}`.toLowerCase().includes(search.toLowerCase());
  });

  const edit = (price: AdminPrice) => {
    setEditing(price.id);
    setDraft({ ...price, effectiveAt: price.effectiveAt.slice(0, 10) });
    setFormError("");
  };
  const updateModel = (modelId: string) => {
    const capabilities = models.find((model) => model.id === modelId)?.capabilities ?? [];
    setDraft({ ...draft, modelId, capability: capabilities[0] ?? "chat" });
  };
  const submit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!draft.modelId) return setFormError("Select a catalogue model.");
    if (!modelOptions.includes(draft.capability)) return setFormError("Select a capability supported by this model.");
    if (!/^v\d+\.\d+$/.test(draft.version.trim())) return setFormError("Use a version such as v1.0.");
    if (!Number.isFinite(draft.credits) || draft.credits <= 0) return setFormError("Price must be a positive number of credits.");
    if (!draft.effectiveAt || !Number.isFinite(Date.parse(draft.effectiveAt))) return setFormError("Choose a valid effective date.");
    setFormError("");
    setPendingSave(true);
  };
  const save = async () => {
    const effectiveAt = new Date(`${draft.effectiveAt}T00:00:00.000Z`).toISOString();
    const result = await mutate(service.savePrice({ ...draft, id: editing ?? draft.id, version: draft.version.trim(), effectiveAt }, role), `Mock pricing version ${editing ? "updated" : "created"}.`);
    if (result.ok) {
      setEditing(null);
      setDraft(blankPrice());
    }
  };

  return (
    <div className="space-y-5">
      <AdminPageHeading title="Pricing versions" description="Keep synthetic rates tied to catalogue models, capabilities and explicit versions. No billing system is connected." />
      <form onSubmit={submit} noValidate className="space-y-4 border border-border bg-card p-4 sm:p-5">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div><h3 className="text-sm font-semibold">{editing ? "Edit pricing version" : "Add a pricing version"}</h3><p className="mt-1 text-xs text-muted-foreground">A current version archives its prior current rate for that model and capability.</p></div>
          {editing && <Button type="button" variant="outline" size="sm" onClick={() => { setEditing(null); setDraft(blankPrice()); setFormError(""); }}>Cancel edit</Button>}
        </div>
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <AdminField id="pricing-model" label="Catalogue model">
            <select id="pricing-model" className={selectClassName} value={draft.modelId} onChange={(event) => updateModel(event.target.value)}>{models.map((model) => <option key={model.id} value={model.id}>{model.name}</option>)}</select>
          </AdminField>
          <AdminField id="pricing-capability" label="Capability">
            <select id="pricing-capability" className={selectClassName} value={draft.capability} onChange={(event) => setDraft({ ...draft, capability: event.target.value as ModelCapability })}>{modelOptions.map((capability) => <option key={capability} value={capability}>{capability.replace("_", " ")}</option>)}</select>
          </AdminField>
          <AdminField id="pricing-version" label="Version">
            <input id="pricing-version" className={inputClassName} value={draft.version} onChange={(event) => setDraft({ ...draft, version: event.target.value })} placeholder="v1.0" />
          </AdminField>
          <AdminField id="pricing-credits" label="Rate (credits)">
            <input id="pricing-credits" className={inputClassName} type="number" inputMode="decimal" min="0.001" max="10000" step="0.001" value={draft.credits} onChange={(event) => setDraft({ ...draft, credits: Number(event.target.value) })} />
          </AdminField>
          <AdminField id="pricing-unit" label="Usage unit">
            <select id="pricing-unit" className={selectClassName} value={draft.unit} onChange={(event) => setDraft({ ...draft, unit: event.target.value as PriceUnit })}>{(["1K tokens", "minute", "image", "request"] as PriceUnit[]).map((unit) => <option key={unit} value={unit}>{unit}</option>)}</select>
          </AdminField>
          <AdminField id="pricing-status" label="Version status">
            <select id="pricing-status" className={selectClassName} value={draft.status} onChange={(event) => setDraft({ ...draft, status: event.target.value as AdminPrice["status"] })}><option value="current">Current</option><option value="scheduled">Scheduled</option><option value="archived">Archived</option></select>
          </AdminField>
          <AdminField id="pricing-effective-date" label="Effective date">
            <input id="pricing-effective-date" className={inputClassName} type="date" value={draft.effectiveAt} onChange={(event) => setDraft({ ...draft, effectiveAt: event.target.value })} />
          </AdminField>
        </div>
        <div className="flex flex-wrap items-center gap-3"><Button type="submit">{editing ? "Review pricing edit" : "Review pricing version"}</Button>{formError && <p role="alert" className="text-sm font-medium text-destructive">{formError}</p>}</div>
      </form>

      <section className="space-y-3">
        <div className="flex flex-col gap-3 border border-border bg-muted/20 p-3 sm:flex-row sm:items-end">
          <SearchBox id="pricing-search" label="Search pricing history" value={search} onChange={setSearch} placeholder="Model or version" />
          <FilterSelect id="pricing-model-filter" label="Model" value={modelFilter} onChange={setModelFilter} options={[["all", "All models"], ...models.map((model) => [model.id, model.name] as [string, string])]} />
          <FilterSelect id="pricing-status-filter" label="Version status" value={statusFilter} onChange={setStatusFilter} options={[["all", "All versions"], ["current", "Current"], ["scheduled", "Scheduled"], ["archived", "Archived"]]} />
        </div>
        {filtered.length === 0 ? <EmptyState title="No pricing versions match" description="Adjust the search or filters to view pricing records." /> : (
          <AdminTable caption="Versioned mock model pricing" columns={["Model", "Capability", "Version", "Rate", "Status", "Effective (UTC)", "Actions"]}>
            {filtered.map((price) => (
              <tr key={price.id} className="border-b border-border last:border-0">
                <td className="px-3 py-3 text-sm font-medium">{models.find((model) => model.id === price.modelId)?.name ?? price.modelId}</td>
                <td className="px-3 py-3 text-xs capitalize">{price.capability.replace("_", " ")}</td>
                <td className="px-3 py-3 font-mono text-xs">{price.version}</td>
                <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(price.credits, 3)} credits / {price.unit}</td>
                <td className="px-3 py-3"><StatusBadge>{price.status}</StatusBadge></td>
                <td className="whitespace-nowrap px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(price.effectiveAt)}</td>
                <td className="px-3 py-3"><Button type="button" variant="outline" size="sm" onClick={() => edit(price)}>Edit</Button></td>
              </tr>
            ))}
          </AdminTable>
        )}
      </section>
      <AdminConfirmation open={pendingSave} title={`${editing ? "Save" : "Create"} pricing version ${draft.version}?`} description="Confirm to change the versioned local price catalogue. This does not alter billing or charge an account." confirmLabel="Confirm pricing change" onCancel={() => setPendingSave(false)} onConfirm={save} />
    </div>
  );
}

export function AdminPricing() {
  const prices = useAdminData("pricing");
  const models = useAdminData("models");
  return <AdminDataBoundary query={prices} label="mock pricing" emptyTitle="No price fixtures" emptyDescription="The selected mock data scenario contains no pricing history.">{(priceItems) => <AdminDataBoundary query={models} label="pricing model links" emptyTitle="No catalogue models" emptyDescription="Add a catalogue model before configuring pricing.">{(modelItems) => <PricingDirectory prices={priceItems} models={modelItems} />}</AdminDataBoundary>}</AdminDataBoundary>;
}

function CreditTools({ users }: { users: import("@/lib/admin-mock").AdminUser[] }) {
  const { service, role, mutate, setScenario } = useAdmin();
  const history = useAdminData("credits");
  const [accountId, setAccountId] = React.useState(users[0]?.id ?? "");
  const [direction, setDirection] = React.useState<"grant" | "deduct">("grant");
  const [amount, setAmount] = React.useState("");
  const [reason, setReason] = React.useState("");
  const [error, setError] = React.useState("");
  const [pending, setPending] = React.useState(false);
  const [filterAccount, setFilterAccount] = React.useState("all");
  const account = users.find((user) => user.id === accountId);
  const filteredHistory = history.status === "ready"
    ? history.data.filter((item) => filterAccount === "all" || item.accountId === filterAccount)
    : [];
  const totalAvailable = users.reduce((sum, user) => sum + user.credits, 0);

  const submit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const numericAmount = Number(amount);
    if (!accountId) return setError("Select a mock account.");
    if (!Number.isFinite(numericAmount) || numericAmount <= 0 || numericAmount > 50000 || Math.round(numericAmount * 1000) !== numericAmount * 1000) return setError("Enter a positive amount up to 50,000 credits, with at most three decimal places.");
    if (reason.trim().length < 10 || !/[a-z]{3}/i.test(reason)) return setError("A meaningful reason of at least 10 characters is required.");
    if (direction === "deduct" && account && numericAmount > account.credits) return setError("The deduction cannot exceed the account’s available credits.");
    setError("");
    setPending(true);
  };
  const adjust = async () => {
    const result = await mutate(service.adjustCredits(accountId, Number(amount), direction, reason, role), `Mock credit ${direction} recorded and reconciled.`);
    if (result.ok) {
      setAmount("");
      setReason("");
    }
  };

  return (
    <div className="space-y-5">
      <AdminPageHeading title="Credits & reconciliation" description="Rehearse account-scoped mock grants and deductions. Every adjustment needs a meaningful reason, explicit confirmation and a local audit record." />
      <section className="grid gap-px border border-border bg-border sm:grid-cols-3">
        <div className="bg-card p-4"><p className="text-xs text-muted-foreground">Available across fixtures</p><p className="mt-1 text-2xl font-semibold tabular-nums">{formatAdminNumber(totalAvailable)} <span className="text-sm font-normal text-muted-foreground">credits</span></p></div>
        <div className="bg-card p-4"><p className="text-xs text-muted-foreground">Local adjustments</p><p className="mt-1 text-2xl font-semibold tabular-nums">{history.status === "ready" ? history.data.length : "—"}</p></div>
        <div className="bg-card p-4"><p className="text-xs text-muted-foreground">Reconciliation rule</p><p className="mt-1 text-sm font-medium">Ledger balance equals account balance</p><p className="text-xs text-muted-foreground">Mutations update both together.</p></div>
      </section>

      <form onSubmit={submit} noValidate className="space-y-4 border border-border bg-card p-4 sm:p-5">
        <div>
          <h3 className="text-sm font-semibold">Adjust a mock account</h3>
          <p className="mt-1 text-xs text-muted-foreground">Positive amounts only. Deductions cannot exceed available account credits.</p>
        </div>
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <AdminField id="credit-account" label="Account">
            <select id="credit-account" className={selectClassName} value={accountId} onChange={(event) => setAccountId(event.target.value)}>{users.map((user) => <option key={user.id} value={user.id}>{user.name} · {formatAdminNumber(user.credits)} available</option>)}</select>
          </AdminField>
          <AdminField id="credit-direction" label="Adjustment type">
            <select id="credit-direction" className={selectClassName} value={direction} onChange={(event) => setDirection(event.target.value as typeof direction)}><option value="grant">Grant</option><option value="deduct">Deduct</option></select>
          </AdminField>
          <AdminField id="credit-amount" label="Amount (credits)" hint="Up to 50,000 · 3 decimal places">
            <input id="credit-amount" aria-required="true" className={inputClassName} type="number" inputMode="decimal" min="0.001" max="50000" step="0.001" value={amount} onChange={(event) => setAmount(event.target.value)} placeholder="e.g. 25" />
          </AdminField>
          <AdminField id="credit-reason" label="Reason" hint="Required · explain the support or reconciliation context">
            <textarea id="credit-reason" aria-required="true" className={textAreaClassName} minLength={10} maxLength={280} value={reason} onChange={(event) => setReason(event.target.value)} placeholder="Why is this account being adjusted?" />
          </AdminField>
        </div>
        {error && <p role="alert" className="text-sm font-medium text-destructive">{error}</p>}
        <div className="flex flex-wrap items-center gap-3">
          <Button type="submit" variant={direction === "deduct" ? "destructive" : "default"}>{direction === "grant" ? "Review credit grant" : "Review credit deduction"}</Button>
          <p className="text-xs text-muted-foreground">The change remains local and will appear in the audit list.</p>
        </div>
      </form>

      <section className="space-y-3">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div><h3 className="text-base font-semibold">Adjustment history</h3><p className="text-xs text-muted-foreground">Reason, actor and post-adjustment balance retained for mock reconciliation.</p></div>
          <FilterSelect id="credit-history-account" label="Account filter" value={filterAccount} onChange={setFilterAccount} options={[["all", "All accounts"], ...users.map((user) => [user.id, user.name] as [string, string])]} />
        </div>
        {history.status === "loading" ? <LoadingState label="Loading credit reconciliation history" rows={2} /> : history.status === "error" ? <ErrorState message={history.message} onRetry={() => setScenario("fixtures")} /> :
          filteredHistory.length === 0 ? <EmptyState title="No local adjustments yet" description="Confirmed grants and deductions will appear here with their reconciliation balances." /> : (
            <AdminTable caption="Credit adjustment and reconciliation history" columns={["Account", "Direction", "Amount", "Balance after", "Reason", "Actor", "Time (UTC)"]}>
              {filteredHistory.map((entry) => (
                <tr key={entry.id} className="border-b border-border last:border-0">
                  <td className="px-3 py-3 text-sm font-medium">{entry.accountName}</td>
                  <td className="px-3 py-3"><StatusBadge>{entry.amount >= 0 ? "grant" : "deduction"}</StatusBadge></td>
                  <td className={`px-3 py-3 text-sm font-medium tabular-nums ${entry.amount < 0 ? "text-destructive" : "text-success"}`}>{entry.amount > 0 ? "+" : ""}{formatAdminNumber(entry.amount, 3)}</td>
                  <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(entry.balanceAfter, 3)}</td>
                  <td className="max-w-64 px-3 py-3 text-xs">{entry.reason}</td>
                  <td className="px-3 py-3 text-xs">{entry.actor}</td>
                  <td className="whitespace-nowrap px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(entry.createdAt)}</td>
                </tr>
              ))}
            </AdminTable>
          )}
      </section>
      <AdminConfirmation open={pending} title={`${direction === "grant" ? "Grant" : "Deduct"} ${amount || "0"} credits?`} description={`${direction === "grant" ? "Add to" : "Subtract from"} ${account?.name ?? "the selected account"}. Reason: “${reason.trim()}”. This local action updates the available balance, reconciliation history and audit trail.`} confirmLabel={`Confirm mock ${direction}`} destructive={direction === "deduct"} onCancel={() => setPending(false)} onConfirm={adjust} />
    </div>
  );
}

export function AdminCredits() {
  const users = useAdminData("users");
  return <AdminDataBoundary query={users} label="mock credit accounts" emptyTitle="No credit accounts" emptyDescription="Select Fixtures in Preview data to load account balances.">{(userItems) => <CreditTools users={userItems} />}</AdminDataBoundary>;
}

function UsageAnalytics({ usage, providers, models }: {
  usage: import("@/lib/admin-mock").AdminUsage[];
  providers: AdminProvider[];
  models: AdminModel[];
}) {
  const [provider, setProvider] = React.useState("all");
  const [capability, setCapability] = React.useState("all");
  const [status, setStatus] = React.useState("all");
  const [search, setSearch] = React.useState("");
  const [fromDate, setFromDate] = React.useState("");
  const [toDate, setToDate] = React.useState("");
  const dateError = fromDate && toDate && toDate < fromDate ? "The end date must be on or after the start date." : "";
  const filtered = usage.filter((item) => {
    const providerName = providers.find((entry) => entry.id === item.providerId)?.name ?? "";
    const modelName = models.find((entry) => entry.id === item.modelId)?.name ?? "";
    const date = item.createdAt.slice(0, 10);
    return (provider === "all" || item.providerId === provider) &&
      (capability === "all" || item.capability === capability) &&
      (status === "all" || item.status === status) &&
      `${item.id} ${providerName} ${modelName}`.toLowerCase().includes(search.toLowerCase()) &&
      (!fromDate || date >= fromDate) &&
      (!toDate || date <= toDate);
  });
  const requests = filtered.reduce((sum, item) => sum + item.requests, 0);
  const credits = filtered.reduce((sum, item) => sum + item.credits, 0);
  const spend = filtered.reduce((sum, item) => sum + item.spend, 0);
  const providerSpend = providers.map((item) => ({
    provider: item,
    spend: filtered.filter((row) => row.providerId === item.id).reduce((sum, row) => sum + row.spend, 0),
  })).filter((item) => item.spend > 0);
  const maxSpend = Math.max(1, ...providerSpend.map((item) => item.spend));

  return (
    <div className="space-y-5">
      <AdminPageHeading title="Usage & spend" description="Explore synthetic request volume, credit consumption and provider spend. Filters operate on safe aggregates and metadata only." />
      <section aria-label="Usage and spend filters" className="grid min-w-0 gap-3 border border-border bg-muted/20 p-3 sm:grid-cols-2 xl:grid-cols-6">
        <SearchBox id="usage-search" label="Search metadata" value={search} onChange={setSearch} placeholder="Request group or model" />
        <FilterSelect id="usage-provider" label="Provider" value={provider} onChange={setProvider} options={[["all", "All providers"], ...providers.map((item) => [item.id, item.name] as [string, string])]} />
        <FilterSelect id="usage-capability" label="Capability" value={capability} onChange={setCapability} options={[["all", "All capabilities"], ...CAPABILITIES.map((item) => [item, item.replace("_", " ")] as [string, string])]} />
        <FilterSelect id="usage-status" label="Outcome" value={status} onChange={setStatus} options={[["all", "All outcomes"], ["completed", "Completed"], ["failed", "Failed"], ["cancelled", "Cancelled"]]} />
        <AdminField id="usage-from" label="From (UTC)"><input id="usage-from" type="date" className={inputClassName} aria-invalid={Boolean(dateError)} value={fromDate} onChange={(event) => setFromDate(event.target.value)} /></AdminField>
        <AdminField id="usage-to" label="To (UTC)"><input id="usage-to" type="date" className={inputClassName} aria-invalid={Boolean(dateError)} value={toDate} onChange={(event) => setToDate(event.target.value)} /></AdminField>
      </section>
      {dateError && <p role="alert" className="text-sm font-medium text-destructive">{dateError}</p>}
      <section aria-label="Filtered usage summary" className="grid gap-px border border-border bg-border sm:grid-cols-3">
        {[["Requests", formatAdminNumber(requests)], ["Credits consumed", formatAdminNumber(credits, 3)], ["Estimated provider spend", formatAdminCurrency(spend)]].map(([label, value]) => (
          <div key={label} className="bg-card p-4"><p className="text-xs text-muted-foreground">{label}</p><p className="mt-1 text-2xl font-semibold tabular-nums">{value}</p></div>
        ))}
      </section>
      <div className="grid min-w-0 gap-5 xl:grid-cols-[0.8fr_1.2fr]">
        <section className="space-y-3 border border-border bg-card p-4">
          <div><h3 className="text-sm font-semibold">Spend by provider</h3><p className="text-xs text-muted-foreground">Estimated USD · filtered range</p></div>
          {providerSpend.length === 0 ? <p className="text-sm text-muted-foreground">No spend recorded for these filters.</p> : <ul className="space-y-4">
            {providerSpend.map(({ provider: item, spend: amount }) => (
              <li key={item.id}>
                <div className="mb-1.5 flex justify-between gap-3 text-xs"><span>{item.name}</span><span className="font-medium tabular-nums">{formatAdminCurrency(amount)}</span></div>
                <div role="meter" aria-label={`${item.name} estimated spend`} aria-valuemin={0} aria-valuemax={maxSpend} aria-valuenow={amount} className="h-2 bg-muted"><span className="block h-full bg-primary" style={{ width: `${amount / maxSpend * 100}%` }} /></div>
              </li>
            ))}
          </ul>}
        </section>
        <section className="min-w-0 space-y-3">
          <div className="flex items-end justify-between gap-3"><div><h3 className="text-sm font-semibold">Usage groups</h3><p className="text-xs text-muted-foreground">Safe synthetic totals · no prompt or response content</p></div><Badge variant="outline">{filtered.length} groups</Badge></div>
          {filtered.length === 0 ? <EmptyState title="No usage matches these filters" description="Adjust the search, date range or status to see mock usage." /> : (
            <AdminTable caption="Filtered safe usage and provider spend metadata" columns={["Time (UTC)", "Provider / model", "Capability", "Outcome", "Requests", "Credits", "Spend"]}>
              {filtered.map((item) => (
                <tr key={item.id} className="border-b border-border last:border-0">
                  <td className="whitespace-nowrap px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(item.createdAt)}</td>
                  <td className="px-3 py-3"><p className="text-xs font-medium">{providers.find((entry) => entry.id === item.providerId)?.name}</p><p className="text-xs text-muted-foreground">{models.find((entry) => entry.id === item.modelId)?.name}</p></td>
                  <td className="px-3 py-3 text-xs capitalize">{item.capability.replace("_", " ")}</td>
                  <td className="px-3 py-3"><StatusBadge>{item.status}</StatusBadge></td>
                  <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(item.requests)}</td>
                  <td className="px-3 py-3 text-sm tabular-nums">{formatAdminNumber(item.credits, 3)}</td>
                  <td className="px-3 py-3 text-sm tabular-nums">{formatAdminCurrency(item.spend)}</td>
                </tr>
              ))}
            </AdminTable>
          )}
        </section>
      </div>
    </div>
  );
}

export function AdminUsage() {
  const usage = useAdminData("usage");
  const providers = useAdminData("providers");
  const models = useAdminData("models");
  return <AdminDataBoundary query={usage} label="synthetic usage" emptyTitle="No usage fixtures" emptyDescription="The selected scenario contains no analytics records.">{(usageItems) => <AdminDataBoundary query={providers} label="usage provider names" emptyTitle="No providers configured" emptyDescription="Provider labels are needed for usage reports.">{(providerItems) => <AdminDataBoundary query={models} label="usage model names" emptyTitle="No models configured" emptyDescription="Model labels are needed for usage reports.">{(modelItems) => <UsageAnalytics usage={usageItems} providers={providerItems} models={modelItems} />}</AdminDataBoundary>}</AdminDataBoundary>}</AdminDataBoundary>;
}

function TraceDirectory({ traces, providers, models }: {
  traces: import("@/lib/admin-mock").AdminTrace[];
  providers: AdminProvider[];
  models: AdminModel[];
}) {
  const [selection, setSelection] = React.useState<string>();
  const [search, setSearch] = React.useState("");
  const [provider, setProvider] = React.useState("all");
  const [status, setStatus] = React.useState("all");
  const { page, setPage, pageCount, visibleRows } = usePagedRows(traces.filter((trace) =>
    `${trace.id} ${trace.requestId} ${trace.region}`.toLowerCase().includes(search.toLowerCase()) &&
    (provider === "all" || trace.providerId === provider) &&
    (status === "all" || trace.status === status)
  ), 5);
  const filtered = traces.filter((trace) =>
    `${trace.id} ${trace.requestId} ${trace.region}`.toLowerCase().includes(search.toLowerCase()) &&
    (provider === "all" || trace.providerId === provider) &&
    (status === "all" || trace.status === status)
  );
  return (
    <div className="space-y-5">
      <AdminPageHeading title="Request traces" description="Browse only synthetic request IDs, provider/model labels, outcomes, regions and timing. Inspect synthetic span timing and metadata." />
      <div className="flex flex-col gap-3 border border-border bg-muted/20 p-3 sm:flex-row sm:items-end">
        <SearchBox id="trace-search" label="Search trace metadata" value={search} onChange={(value) => { setSearch(value); setPage(1); }} placeholder="Trace ID, request ID or region" />
        <FilterSelect id="trace-provider" label="Provider" value={provider} onChange={(value) => { setProvider(value); setPage(1); }} options={[["all", "All providers"], ...providers.map((item) => [item.id, item.name] as [string, string])]} />
        <FilterSelect id="trace-status" label="Outcome" value={status} onChange={(value) => { setStatus(value); setPage(1); }} options={[["all", "All outcomes"], ["completed", "Completed"], ["failed", "Failed"], ["cancelled", "Cancelled"]]} />
      </div>
      {filtered.length === 0 ? <EmptyState title="No traces match these filters" description="Try a different search, provider or outcome." /> : (
        <div className="space-y-3">
          <AdminTable caption="Safe mock trace metadata only" columns={["Trace", "Request ID", "Provider", "Model", "Outcome", "Duration", "Region", "Time (UTC)", "Detail"]}>
            {visibleRows.map((trace) => (
              <tr key={trace.id} className="border-b border-border last:border-0">
                <td className="px-3 py-3 font-mono text-xs">{trace.id}</td>
                <td className="px-3 py-3 font-mono text-xs">{trace.requestId}</td>
                <td className="px-3 py-3 text-xs">{providers.find((item) => item.id === trace.providerId)?.name}</td>
                <td className="px-3 py-3 text-xs">{models.find((item) => item.id === trace.modelId)?.name}</td>
                <td className="px-3 py-3"><StatusBadge>{trace.status}</StatusBadge></td>
                <td className="px-3 py-3 text-xs tabular-nums">{trace.durationMs} ms</td>
                <td className="px-3 py-3 text-xs">{trace.region}</td>
                <td className="whitespace-nowrap px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(trace.createdAt)}</td>
                <td className="px-3 py-3"><Button type="button" size="sm" variant="outline" onClick={() => setSelection(trace.id)}>Inspect</Button></td>
              </tr>
            ))}
          </AdminTable>
          <AdminPagination page={page} setPage={setPage} pageCount={pageCount} itemCount={filtered.length} />
          {selection && filtered.some((trace) => trace.id === selection) && <MockWaterfall key={selection} id={selection} diagnostic />}
        </div>
      )}
    </div>
  );
}

export function AdminTraces() {
  const traces = useAdminData("traces");
  const providers = useAdminData("providers");
  const models = useAdminData("models");
  return <AdminDataBoundary query={traces} label="safe trace metadata" emptyTitle="No trace fixtures" emptyDescription="The selected scenario contains no trace metadata.">{(traceItems) => <AdminDataBoundary query={providers} label="trace provider labels" emptyTitle="No providers configured" emptyDescription="Provider labels are needed for trace metadata.">{(providerItems) => <AdminDataBoundary query={models} label="trace model labels" emptyTitle="No models configured" emptyDescription="Model labels are needed for trace metadata.">{(modelItems) => <TraceDirectory traces={traceItems} providers={providerItems} models={modelItems} />}</AdminDataBoundary>}</AdminDataBoundary>}</AdminDataBoundary>;
}

function SettingsEditor({ initial, flags, models }: { initial: AdminSetting; flags: AdminFeatureFlag[]; models: AdminModel[] }) {
  const { service, role, mutate } = useAdmin();
  const isSuperAdmin = role === "super_admin";
  const [draft, setDraft] = React.useState<AdminSetting>(initial);
  const [formError, setFormError] = React.useState("");
  const [pendingSave, setPendingSave] = React.useState(false);
  const [pendingFlag, setPendingFlag] = React.useState<{ key: AdminFeatureFlag["key"]; enabled: boolean; description: string } | null>(null);

  const submit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!models.some((model) => model.id === draft.defaultModelId)) return setFormError("Select an existing catalogue model.");
    if (!Number.isInteger(draft.maxRequestsPerMinute) || draft.maxRequestsPerMinute < 1 || draft.maxRequestsPerMinute > 10000) return setFormError("Requests per minute must be an integer from 1 to 10,000.");
    if (!Number.isInteger(draft.traceRetentionDays) || draft.traceRetentionDays < 1 || draft.traceRetentionDays > 90) return setFormError("Trace retention must be an integer from 1 to 90 days.");
    setFormError("");
    setPendingSave(true);
  };
  const save = async () => {
    await mutate(service.saveSettings(draft, role), "Mock settings saved.");
  };

  return (
    <div className="space-y-5">
      <AdminPageHeading title="Settings & feature flags" description="Edit typed preview configuration and rehearse confirmed feature-flag changes. These controls do not configure production systems." />
      <form onSubmit={submit} noValidate className="space-y-4 border border-border bg-card p-4 sm:p-5">
        <div><h3 className="text-sm font-semibold">System preview settings</h3><p className="mt-1 text-xs text-muted-foreground">Validation runs in the UI and mock service before a local update.</p></div>
        <div className="grid gap-3 sm:grid-cols-3">
          <AdminField id="settings-default-model" label="Default model">
            <select id="settings-default-model" className={selectClassName} value={draft.defaultModelId} onChange={(event) => setDraft({ ...draft, defaultModelId: event.target.value })}>{models.map((model) => <option key={model.id} value={model.id}>{model.name}</option>)}</select>
          </AdminField>
          <AdminField id="settings-rate-limit" label="Requests per minute" hint="Integer · 1–10,000">
            <input id="settings-rate-limit" className={inputClassName} type="number" min="1" max="10000" step="1" value={draft.maxRequestsPerMinute} onChange={(event) => setDraft({ ...draft, maxRequestsPerMinute: Number(event.target.value) })} />
          </AdminField>
          <AdminField id="settings-retention" label="Trace metadata retention (days)" hint="Integer · 1–90">
            <input id="settings-retention" className={inputClassName} type="number" min="1" max="90" step="1" value={draft.traceRetentionDays} onChange={(event) => setDraft({ ...draft, traceRetentionDays: Number(event.target.value) })} />
          </AdminField>
        </div>
        <div className="flex flex-wrap items-center gap-3"><Button type="submit">Review settings</Button>{formError && <p role="alert" className="text-sm font-medium text-destructive">{formError}</p>}</div>
      </form>

      <section className="space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div><h3 className="text-base font-semibold">Feature flags</h3><p className="text-xs text-muted-foreground">Typed mock switches; each change asks for confirmation.</p></div>
          <Badge variant="outline" className="gap-1"><LockKeyhole className="size-3" aria-hidden="true" />Super Admin only · mock presentation</Badge>
        </div>
        <ul className="divide-y divide-border border border-border bg-card">
          {flags.map((flag) => (
            <li key={flag.key} className="flex flex-col justify-between gap-3 p-4 sm:flex-row sm:items-center">
              <div className="min-w-0">
                <p className="font-mono text-sm font-medium">{flag.key}</p>
                <p className="text-xs text-muted-foreground">{flag.description}</p>
              </div>
              <div className="flex items-center gap-3">
                {!isSuperAdmin && <span className="text-xs font-medium text-muted-foreground">Requires Super Admin preview</span>}
                <label className="inline-flex items-center gap-2 text-sm">
                  <input type="checkbox" checked={flag.enabled} disabled={!isSuperAdmin} aria-label={`Enable ${flag.key}`} onChange={(event) => setPendingFlag({ key: flag.key, enabled: event.target.checked, description: flag.description })} className="size-4 accent-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring disabled:opacity-60" />
                  <span>{flag.enabled ? "Enabled" : "Disabled"}</span>
                </label>
              </div>
            </li>
          ))}
        </ul>
      </section>
      <AdminConfirmation open={pendingSave} title="Save mock settings?" description="Confirm to update the typed settings fixture and append a local audit event. No live service is changed." confirmLabel="Confirm settings" onCancel={() => setPendingSave(false)} onConfirm={save} />
      <AdminConfirmation open={pendingFlag !== null} title={`Change ${pendingFlag?.key ?? "feature flag"}?`} description={`${pendingFlag?.description ?? ""} This Super Admin-only preview action changes local mock state only.`} confirmLabel="Confirm feature flag" onCancel={() => setPendingFlag(null)} onConfirm={async () => {
        if (!pendingFlag) return;
        await mutate(service.setFeatureFlag(pendingFlag.key, pendingFlag.enabled, role), "Mock feature flag updated.");
      }} />
    </div>
  );
}

export function AdminSettings() {
  const settings = useAdminData("settings");
  const flags = useAdminData("flags");
  const models = useAdminData("models");
  return <AdminDataBoundary query={settings} label="mock settings">{(settingsData) => <AdminDataBoundary query={flags} label="mock feature flags" emptyTitle="No feature flag fixtures" emptyDescription="There are no feature flags in this scenario.">{(flagItems) => <AdminDataBoundary query={models} label="settings model options" emptyTitle="No catalogue models" emptyDescription="Add a catalogue model before configuring the default.">{(modelItems) => <SettingsEditor initial={settingsData} flags={flagItems} models={modelItems} />}</AdminDataBoundary>}</AdminDataBoundary>}</AdminDataBoundary>;
}

function AuditDirectory({ entries }: { entries: AdminAuditEntry[] }) {
  const [search, setSearch] = React.useState("");
  const [actor, setActor] = React.useState("all");
  const [action, setAction] = React.useState("all");
  const filtered = entries.filter((entry) =>
    `${entry.actor} ${entry.action} ${entry.target} ${entry.reason} ${entry.timestamp}`.toLowerCase().includes(search.toLowerCase()) &&
    (actor === "all" || entry.actor === actor) &&
    (action === "all" || entry.action === action)
  );
  const { page, setPage, pageCount, visibleRows } = usePagedRows(filtered, 5);
  const actions = [...new Set(entries.map((entry) => entry.action))];
  return (
    <div className="space-y-5">
      <AdminPageHeading title="Audit log" description="Review actor, action, target, reason and UTC timestamp for fixture events and mock mutations. This list contains no unrestricted activity history." />
      <div className="grid gap-3 border border-border bg-muted/20 p-3 sm:grid-cols-3">
        <SearchBox id="audit-search" label="Search audit fields" value={search} onChange={(value) => { setSearch(value); setPage(1); }} placeholder="Actor, target, reason or time" />
        <FilterSelect id="audit-actor" label="Actor" value={actor} onChange={(value) => { setActor(value); setPage(1); }} options={[["all", "All actors"], ...[...new Set(entries.map((entry) => entry.actor))].map((item) => [item, item] as [string, string])]} />
        <FilterSelect id="audit-action" label="Action" value={action} onChange={(value) => { setAction(value); setPage(1); }} options={[["all", "All actions"], ...actions.map((item) => [item, item] as [string, string])]} />
      </div>
      {filtered.length === 0 ? <EmptyState title="No audit events match" description="Try another search or choose a different actor or action." /> : (
        <div className="space-y-3">
          <AdminTable caption="Mock administrative audit events with actor, action, target, reason and UTC timestamp" columns={["Actor", "Action", "Target", "Reason", "Timestamp (UTC)"]}>
            {visibleRows.map((entry) => (
              <tr key={entry.id} className="border-b border-border last:border-0">
                <td className="px-3 py-3 text-xs font-medium">{entry.actor}</td>
                <td className="px-3 py-3 font-mono text-xs">{entry.action}</td>
                <td className="px-3 py-3 text-xs">{entry.target}</td>
                <td className="max-w-72 px-3 py-3 text-xs text-muted-foreground">{entry.reason}</td>
                <td className="whitespace-nowrap px-3 py-3 text-xs text-muted-foreground">{formatAdminTimestamp(entry.timestamp)}</td>
              </tr>
            ))}
          </AdminTable>
          <AdminPagination page={page} setPage={setPage} pageCount={pageCount} itemCount={filtered.length} />
        </div>
      )}
    </div>
  );
}

export function AdminAudit() {
  const query = useAdminData("audit");
  return <AdminDataBoundary query={query} label="mock audit history" emptyTitle="No audit events" emptyDescription="Fixture and confirmed mock changes will appear here.">{(entries) => <AuditDirectory entries={entries} />}</AdminDataBoundary>;
}

export type AdminSection = "users" | "providers" | "models" | "pricing" | "credits" | "usage" | "traces" | "settings" | "audit";

export function AdminSectionContent({ section }: { section: string }) {
  switch (section as AdminSection) {
    case "users": return <AdminUsers />;
    case "providers": return <AdminProviders />;
    case "models": return <AdminModels />;
    case "pricing": return <AdminPricing />;
    case "credits": return <AdminCredits />;
    case "usage": return <AdminUsage />;
    case "traces": return <AdminTraces />;
    case "settings": return <AdminSettings />;
    case "audit": return <AdminAudit />;
    default: return null;
  }
}
