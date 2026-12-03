"use client";

import { AudioLines, Image, MessageSquareText } from "lucide-react";

import { type DataTableColumn } from "@/components/patterns/data-table";
import { FormField } from "@/components/patterns/form-field";
import { EmptyState } from "@/components/patterns/state-view";
import { Badge } from "@/components/ui/badge";
import { Input } from "@/components/ui/input";
import type {
  CreditTransaction,
  ModelCatalogueItem,
  ModelCapability,
  QueryOptions,
  RequestUsage,
  WebsiteServices,
} from "@/lib/services";

import { useDashboardQuery } from "./dashboard-provider";
import {
  DashboardHeading,
  DashboardState,
  formatCredits,
  formatTimestamp,
} from "./dashboard-primitives";
import {
  ChoiceFilter,
  FilterBar,
  ListPager,
  RecordTable,
  SearchFilter,
  filterOptions,
  matchesSearch,
  pageOf,
  useListFilters,
} from "./list-controls";

const CAPABILITIES = {
  chat: { label: "Chat", icon: MessageSquareText },
  live_voice: { label: "Live voice", icon: AudioLines },
  image: { label: "Image generation & editing", icon: Image },
} satisfies Record<ModelCapability, { label: string; icon: typeof MessageSquareText }>;

const CAPABILITY_OPTIONS = Object.entries(CAPABILITIES).map(([value, { label }]) => ({
  value,
  label,
}));

const MODEL_STATUS = {
  active: { label: "Active", dot: "bg-success" },
  degraded: { label: "Degraded", dot: "bg-warning" },
  disabled: { label: "Disabled", dot: "bg-muted-foreground" },
};

const REQUEST_STATUS = {
  completed: { label: "Completed", dot: "bg-success" },
  failed: { label: "Failed", dot: "bg-destructive" },
  cancelled: { label: "Cancelled", dot: "bg-muted-foreground" },
};

const TRANSACTION_TYPES = {
  starter_grant: "Starter grant",
  usage: "Usage debit",
  adjustment: "Adjustment",
} satisfies Record<CreditTransaction["type"], string>;

const MODEL_STATUS_OPTIONS = Object.entries(MODEL_STATUS).map(([value, { label }]) => ({ value, label }));
const REQUEST_STATUS_OPTIONS = Object.entries(REQUEST_STATUS).map(([value, { label }]) => ({ value, label }));
const TRANSACTION_TYPE_OPTIONS = Object.entries(TRANSACTION_TYPES).map(([value, label]) => ({ value, label }));

const MODEL_FILTERS = { search: "", provider: "", capability: "", status: "" };
const USAGE_FILTERS = { search: "", provider: "", capability: "", status: "", from: "", to: "" };
const TRANSACTION_FILTERS = { search: "", type: "" };

function listModels(services: WebsiteServices, options: QueryOptions) {
  return services.catalogue.listModels({ ...options, includeDisabled: true });
}

function listUsage(services: WebsiteServices, options: QueryOptions) {
  return services.account.listUsage(options);
}

function listTransactions(services: WebsiteServices, options: QueryOptions) {
  return services.account.listTransactions(options);
}

function StatusBadge({ label, dot }: { label: string; dot: string }) {
  return (
    <Badge variant="outline" className="h-6 gap-1.5 rounded-full px-2.5">
      <span aria-hidden="true" className={`size-1.5 rounded-full ${dot}`} />
      {label}
    </Badge>
  );
}

function ModelCard({ model }: { model: ModelCatalogueItem }) {
  return (
    <article className="flex min-w-0 flex-col overflow-hidden rounded-xl border border-border bg-card">
      <div className="flex flex-1 flex-col gap-4 p-5">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <div className="min-w-0">
            <p className="text-sm text-muted-foreground">{model.provider}</p>
            <h2 className="mt-1 text-lg font-semibold tracking-tight">{model.name}</h2>
          </div>
          <StatusBadge {...MODEL_STATUS[model.status]} />
        </div>
        <ul aria-label="Capabilities" className="flex flex-wrap gap-2">
          {model.capabilities.map((capability) => {
            const { label, icon: Icon } = CAPABILITIES[capability];
            return (
              <li key={capability}>
                <Badge variant="secondary" className="h-auto min-h-6 whitespace-normal rounded-md">
                  <Icon aria-hidden="true" />
                  {label}
                </Badge>
              </li>
            );
          })}
        </ul>
      </div>
      <div className="border-t border-border bg-muted/35 px-5 py-4">
        <h3 className="mb-2 text-xs font-medium text-muted-foreground">Mock pricing</h3>
        <dl className="space-y-2">
          {model.prices.map((price) => (
            <div
              key={`${price.capability}-${price.unit}`}
              className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 text-sm"
            >
              <dt>{CAPABILITIES[price.capability].label}</dt>
              <dd className="tabular-nums">
                <strong>{formatCredits(price.credits)}</strong>{" "}
                <span className="text-muted-foreground">credits / {price.unit}</span>
              </dd>
            </div>
          ))}
        </dl>
      </div>
    </article>
  );
}

export function ModelsView() {
  const query = useDashboardQuery(listModels);
  const { filters, hasFilters, update, reset, page, setPage } = useListFilters(MODEL_FILTERS);

  return (
    <>
      <DashboardHeading title="AI Models" description="Compare capabilities, availability, and illustrative Dialo Credit rates." />
      <DashboardState
        query={query}
        label="model catalogue"
        emptyTitle="No model fixtures"
        emptyDescription="Model cards appear here when the preview contains catalogue entries."
      >
        {(models) => {
          const results = models.filter((model) =>
            matchesSearch(filters.search, model.name, model.id, model.provider) &&
            (!filters.provider || model.provider === filters.provider) &&
            (!filters.capability || model.capabilities.some((value) => value === filters.capability)) &&
            (!filters.status || model.status === filters.status),
          );
          const paged = pageOf(results, page, 6);

          return (
            <>
              <FilterBar
                label="Model filters"
                onReset={hasFilters ? reset : undefined}
                className="xl:grid-cols-[minmax(0,1.4fr)_repeat(3,minmax(0,1fr))]"
              >
                <SearchFilter
                  label="Search models"
                  value={filters.search}
                  onChange={(value) => update("search", value)}
                />
                <ChoiceFilter
                  label="Provider"
                  allLabel="All providers"
                  options={filterOptions(models.map((model) => model.provider))}
                  value={filters.provider}
                  onChange={(value) => update("provider", value)}
                />
                <ChoiceFilter
                  label="Capability"
                  allLabel="All capabilities"
                  options={CAPABILITY_OPTIONS}
                  value={filters.capability}
                  onChange={(value) => update("capability", value)}
                />
                <ChoiceFilter
                  label="Status"
                  allLabel="All statuses"
                  options={MODEL_STATUS_OPTIONS}
                  value={filters.status}
                  onChange={(value) => update("status", value)}
                />
              </FilterBar>
              {results.length ? (
                <>
                  <p role="status" className="text-sm text-muted-foreground">
                    {results.length} {results.length === 1 ? "model" : "models"}
                  </p>
                  <div className="grid min-w-0 gap-4 md:grid-cols-2 2xl:grid-cols-3">
                    {paged.rows.map((model) => <ModelCard key={model.id} model={model} />)}
                  </div>
                  {paged.pageCount > 1 && (
                    <ListPager label="Models" {...paged} onPageChange={setPage} />
                  )}
                </>
              ) : (
                <EmptyState
                  title="No models match your filters"
                  description="Try a different search, provider, capability, or status."
                />
              )}
            </>
          );
        }}
      </DashboardState>
    </>
  );
}

const usageColumns: ReadonlyArray<DataTableColumn<RequestUsage>> = [
  {
    id: "request",
    header: "Request ID",
    cell: (row) => <span className="font-mono text-xs">{row.id}</span>,
  },
  {
    id: "model",
    header: "Model & provider",
    cell: (row) => (
      <>
        <span className="block font-medium">{row.modelName}</span>
        <span className="block text-xs text-muted-foreground">{row.provider}</span>
      </>
    ),
  },
  { id: "capability", header: "Capability", cell: (row) => CAPABILITIES[row.capability].label },
  {
    id: "created",
    header: "Time (UTC)",
    cell: (row) => (
      <time dateTime={row.createdAt} className="text-xs tabular-nums">
        {formatTimestamp(row.createdAt)}
      </time>
    ),
  },
  {
    id: "units",
    header: "Billable usage",
    align: "right",
    cell: (row) => (
      <span className="tabular-nums">
        {formatCredits(row.units)} {row.units === 1 ? row.unit.slice(0, -1) : row.unit}
      </span>
    ),
  },
  {
    id: "credits",
    header: "Dialo Credits",
    align: "right",
    cell: (row) => <span className="font-medium tabular-nums">{formatCredits(row.credits)}</span>,
  },
  { id: "status", header: "Status", cell: (row) => <StatusBadge {...REQUEST_STATUS[row.status]} /> },
];

export function UsageView() {
  const query = useDashboardQuery(listUsage);
  const { filters, hasFilters, update, reset, page, setPage } = useListFilters(USAGE_FILTERS);
  const invalidRange = Boolean(filters.from && filters.to && filters.from > filters.to);

  return (
    <>
      <DashboardHeading title="Usage" description="Review mock requests, billable units, and the credits each request consumed." />
      <DashboardState
        query={query}
        label="request usage"
        emptyTitle="No usage fixtures"
        emptyDescription="Usage records appear here when the preview contains model requests."
      >
        {(usage) => {
          const results = usage.filter((request) => {
            const date = request.createdAt.slice(0, 10);
            return matchesSearch(filters.search, request.id, request.modelName, request.modelId, request.provider) &&
              (!filters.provider || request.provider === filters.provider) &&
              (!filters.capability || request.capability === filters.capability) &&
              (!filters.status || request.status === filters.status) &&
              (!filters.from || date >= filters.from) &&
              (!filters.to || date <= filters.to);
          });
          const paged = pageOf(results, page, 5);

          return (
            <>
              <FilterBar label="Usage filters" onReset={hasFilters ? reset : undefined} className="lg:grid-cols-3">
                <SearchFilter
                  label="Search requests"
                  value={filters.search}
                  onChange={(value) => update("search", value)}
                />
                <ChoiceFilter
                  label="Provider"
                  allLabel="All providers"
                  options={filterOptions(usage.map((request) => request.provider))}
                  value={filters.provider}
                  onChange={(value) => update("provider", value)}
                />
                <ChoiceFilter
                  label="Capability"
                  allLabel="All capabilities"
                  options={CAPABILITY_OPTIONS}
                  value={filters.capability}
                  onChange={(value) => update("capability", value)}
                />
                <ChoiceFilter
                  label="Status"
                  allLabel="All statuses"
                  options={REQUEST_STATUS_OPTIONS}
                  value={filters.status}
                  onChange={(value) => update("status", value)}
                />
                <FormField id="usage-from-date" label="From date (UTC)">
                  {(props) => (
                    <Input
                      {...props}
                      type="date"
                      value={filters.from}
                      onChange={(event) => update("from", event.target.value)}
                      className="h-10 rounded-md text-sm"
                    />
                  )}
                </FormField>
                <FormField
                  id="usage-to-date"
                  label="To date (UTC)"
                  error={invalidRange ? "The end date must be on or after the start date." : undefined}
                >
                  {(props) => (
                    <Input
                      {...props}
                      type="date"
                      value={filters.to}
                      onChange={(event) => update("to", event.target.value)}
                      className="h-10 rounded-md text-sm"
                    />
                  )}
                </FormField>
              </FilterBar>
              {!invalidRange && (results.length ? (
                <>
                  <RecordTable caption="Per-request usage" columns={usageColumns} rows={paged.rows} minWidth="min-w-[53rem]" />
                  <ListPager label="Usage" {...paged} onPageChange={setPage} />
                </>
              ) : (
                <EmptyState
                  title="No requests match your filters"
                  description="Try widening the date range or changing your filters."
                />
              ))}
            </>
          );
        }}
      </DashboardState>
    </>
  );
}

const transactionColumns: ReadonlyArray<DataTableColumn<CreditTransaction>> = [
  {
    id: "description",
    header: "Transaction",
    cell: (row) => (
      <>
        <span className="block font-medium">{row.description}</span>
        <span className="block font-mono text-xs text-muted-foreground">{row.id}</span>
      </>
    ),
  },
  { id: "type", header: "Type", cell: (row) => <Badge variant="outline" className="rounded-full">{TRANSACTION_TYPES[row.type]}</Badge> },
  {
    id: "created",
    header: "Time (UTC)",
    cell: (row) => (
      <time dateTime={row.createdAt} className="text-xs tabular-nums">
        {formatTimestamp(row.createdAt)}
      </time>
    ),
  },
  {
    id: "credits",
    header: "Credit change",
    align: "right",
    cell: (row) => (
      <span className="font-medium tabular-nums">
        {row.credits > 0 ? "+" : ""}{formatCredits(row.credits)}
      </span>
    ),
  },
  { id: "balance", header: "Balance (credits)", align: "right", cell: (row) => <span className="tabular-nums">{formatCredits(row.balance)}</span> },
];

export function TransactionsView() {
  const query = useDashboardQuery(listTransactions);
  const { filters, hasFilters, update, reset, page, setPage } = useListFilters(TRANSACTION_FILTERS);

  return (
    <>
      <DashboardHeading title="Transactions" description="Follow credits added and deducted in the mock account ledger." />
      <DashboardState
        query={query}
        label="credit transactions"
        emptyTitle="No credit transactions"
        emptyDescription="Grants, usage debits, and manual adjustments appear here when the preview contains ledger entries."
      >
        {(transactions) => {
          const results = transactions.filter((record) =>
            matchesSearch(filters.search, record.description, record.id) && (!filters.type || record.type === filters.type),
          );
          const paged = pageOf(results, page, 5);

          return (
            <>
              <FilterBar
                label="Transaction filters"
                onReset={hasFilters ? reset : undefined}
                className="sm:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]"
              >
                <SearchFilter
                  label="Search transactions"
                  value={filters.search}
                  onChange={(value) => update("search", value)}
                />
                <ChoiceFilter
                  label="Transaction type"
                  allLabel="All transaction types"
                  options={TRANSACTION_TYPE_OPTIONS}
                  value={filters.type}
                  onChange={(value) => update("type", value)}
                />
              </FilterBar>
              {results.length ? (
                <>
                  <RecordTable caption="Credit transaction history" columns={transactionColumns} rows={paged.rows} minWidth="min-w-[43rem]" />
                  <ListPager label="Transactions" {...paged} onPageChange={setPage} />
                </>
              ) : (
                <EmptyState
                  title="No transactions match your filters"
                  description="Try a different transaction type or search term."
                />
              )}
            </>
          );
        }}
      </DashboardState>
    </>
  );
}
