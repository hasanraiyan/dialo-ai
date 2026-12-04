"use client";

import * as React from "react";

import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { EmptyState, ErrorState, LoadingState } from "@/components/patterns/state-view";
import {
  Table,
  TableBody,
  TableCaption,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import type {
  AdminAuditEntry,
  AdminCreditAdjustment,
  AdminFeatureFlag,
  AdminModel,
  AdminMockService,
  AdminOverview,
  AdminPrice,
  AdminProvider,
  AdminQueryOptions,
  AdminServiceResult,
  AdminSetting,
  AdminTrace,
  AdminUsage,
  AdminUser,
} from "@/lib/admin-mock";
import { getAdminScenarioOptions } from "@/lib/admin-mock";

import { useAdmin } from "./admin-provider";

export interface AdminDataMap {
  overview: AdminOverview;
  users: AdminUser[];
  providers: AdminProvider[];
  models: AdminModel[];
  pricing: AdminPrice[];
  credits: AdminCreditAdjustment[];
  usage: AdminUsage[];
  traces: AdminTrace[];
  settings: AdminSetting;
  flags: AdminFeatureFlag[];
  audit: AdminAuditEntry[];
}

type AdminDataKey = keyof AdminDataMap;
type AdminLoaderMap = {
  [K in AdminDataKey]: (service: AdminMockService, options: AdminQueryOptions) => Promise<AdminServiceResult<AdminDataMap[K]>>;
};

const loaders: AdminLoaderMap = {
  overview: (service, options) => service.getOverview(options),
  users: (service, options) => service.listUsers(options),
  providers: (service, options) => service.listProviders(options),
  models: (service, options) => service.listModels(options),
  pricing: (service, options) => service.listPrices(options),
  credits: (service, options) => service.listCreditAdjustments(options),
  usage: (service, options) => service.listUsage(options),
  traces: (service, options) => service.listTraces(options),
  settings: (service, options) => service.getSettings(options),
  flags: (service, options) => service.listFeatureFlags(options),
  audit: (service, options) => service.listAudit(options),
};

export type AdminQuery<T> =
  | { status: "loading"; data: null }
  | { status: "error"; data: null; message: string }
  | { status: "ready"; data: T };

export function useAdminData<K extends AdminDataKey>(key: K): AdminQuery<AdminDataMap[K]> {
  const { service, scenario, revision } = useAdmin();
  const requestKey = `${key}:${scenario}:${revision}`;
  const [savedQuery, setSavedQuery] = React.useState<{
    key: string;
    query: AdminQuery<AdminDataMap[K]>;
  }>({ key: "", query: { status: "loading", data: null } });

  React.useEffect(() => {
    let active = true;
    if (scenario === "loading") return () => { active = false; };
    void loaders[key](service, getAdminScenarioOptions(scenario)).then((result) => {
      if (!active) return;
      if (result.ok) setSavedQuery({ key: requestKey, query: { status: "ready", data: result.data } });
      else setSavedQuery({ key: requestKey, query: { status: "error", data: null, message: result.error.message } });
    }).catch(() => {
      if (active) setSavedQuery({
        key: requestKey,
        query: { status: "error", data: null, message: "Unable to load isolated mock admin data." },
      });
    });
    return () => { active = false; };
  }, [key, requestKey, service, scenario, revision]);

  return savedQuery.key === requestKey
    ? savedQuery.query
    : { status: "loading", data: null };
}

export function AdminDataBoundary<T>({
  query,
  label,
  emptyTitle = "No mock records",
  emptyDescription = "This preview scenario contains no records.",
  children,
}: {
  query: AdminQuery<T>;
  label: string;
  emptyTitle?: string;
  emptyDescription?: string;
  children: (data: T) => React.ReactNode;
}) {
  const { setScenario } = useAdmin();
  if (query.status === "loading") return <LoadingState label={`Loading ${label}`} rows={4} />;
  if (query.status === "error") return <ErrorState message={query.message} onRetry={() => setScenario("fixtures")} />;
  if (Array.isArray(query.data) && query.data.length === 0) {
    return <EmptyState title={emptyTitle} description={emptyDescription} />;
  }
  return <>{children(query.data)}</>;
}

export function AdminPageHeading({ title, description, actions }: {
  title: string;
  description: string;
  actions?: React.ReactNode;
}) {
  return (
    <header className="flex flex-col justify-between gap-3 border-b border-border pb-4 sm:flex-row sm:items-end">
      <div className="min-w-0 space-y-1">
        <p className="text-[11px] font-semibold tracking-[0.13em] text-primary uppercase">Operations / {title}</p>
        <h2 className="text-2xl font-semibold tracking-tight sm:text-3xl">{title}</h2>
        <p className="max-w-3xl text-sm leading-relaxed text-muted-foreground">{description}</p>
      </div>
      {actions && <div className="flex flex-wrap gap-2">{actions}</div>}
    </header>
  );
}

export function AdminTable({ caption, columns, children, className = "" }: {
  caption: string;
  columns: string[];
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <div className={`overflow-x-auto border border-border bg-card ${className}`}>
      <Table>
        <TableCaption className="sr-only">{caption}</TableCaption>
        <TableHeader>
          <TableRow>
            {columns.map((column) => <TableHead key={column} scope="col" className="whitespace-nowrap">{column}</TableHead>)}
          </TableRow>
        </TableHeader>
        <TableBody>{children}</TableBody>
      </Table>
    </div>
  );
}

export function AdminPagination({
  page,
  setPage,
  pageCount,
  itemCount,
}: {
  page: number;
  setPage: (page: number) => void;
  pageCount: number;
  itemCount: number;
}) {
  const currentPage = Math.min(page, pageCount);
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 text-xs text-muted-foreground">
      <p>{itemCount} {itemCount === 1 ? "record" : "records"} · Page {currentPage} of {pageCount}</p>
      <div className="flex gap-2">
        <Button type="button" variant="outline" size="sm" onClick={() => setPage(Math.max(1, currentPage - 1))} disabled={currentPage === 1}>Previous</Button>
        <Button type="button" variant="outline" size="sm" onClick={() => setPage(Math.min(pageCount, currentPage + 1))} disabled={currentPage === pageCount}>Next</Button>
      </div>
    </div>
  );
}

export function AdminConfirmation({
  open,
  title,
  description,
  confirmLabel = "Confirm mock change",
  destructive = false,
  onCancel,
  onConfirm,
}: {
  open: boolean;
  title: string;
  description: string;
  confirmLabel?: string;
  destructive?: boolean;
  onCancel: () => void;
  onConfirm: () => void | Promise<void>;
}) {
  const [pending, setPending] = React.useState(false);
  const handleConfirm = async () => {
    setPending(true);
    try {
      await onConfirm();
    } finally {
      setPending(false);
      onCancel();
    }
  };
  return (
    <AlertDialog open={open} onOpenChange={(nextOpen) => { if (!nextOpen && !pending) onCancel(); }}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>{title}</AlertDialogTitle>
          <AlertDialogDescription>{description}</AlertDialogDescription>
        </AlertDialogHeader>
        <AlertDialogFooter>
          <AlertDialogCancel disabled={pending}>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant={destructive ? "destructive" : "default"}
            disabled={pending}
            onClick={handleConfirm}
          >
            {pending ? "Applying…" : confirmLabel}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  );
}

export function StatusBadge({ children }: { children: string }) {
  const styles: Record<string, string> = {
    active: "border-success/50 bg-success/10 text-success",
    healthy: "border-success/50 bg-success/10 text-success",
    completed: "border-success/50 bg-success/10 text-success",
    current: "border-success/50 bg-success/10 text-success",
    degraded: "border-warning/60 bg-warning/15 text-warning-foreground",
    failed: "border-destructive/50 bg-destructive/10 text-destructive",
    suspended: "border-destructive/50 bg-destructive/10 text-destructive",
    disabled: "border-border bg-muted text-muted-foreground",
    cancelled: "border-border bg-muted text-muted-foreground",
    archived: "border-border bg-muted text-muted-foreground",
    scheduled: "border-info/50 bg-info/10 text-info",
  };
  return <Badge variant="outline" className={`capitalize ${styles[children] ?? ""}`}>{children.replaceAll("_", " ")}</Badge>;
}

export const inputClassName = "h-9 min-w-0 w-full border border-input bg-background px-2.5 text-sm text-foreground placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring aria-invalid:border-destructive";
export const selectClassName = `${inputClassName} pr-7`;
export const textAreaClassName = "min-h-20 w-full border border-input bg-background px-2.5 py-2 text-sm text-foreground placeholder:text-muted-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring aria-invalid:border-destructive";

export function AdminField({ id, label, error, hint, children }: {
  id: string;
  label: string;
  error?: string;
  hint?: string;
  children: React.ReactNode;
}) {
  return (
    <div className="min-w-0 space-y-1.5">
      <label htmlFor={id} className="block text-sm font-medium">{label}</label>
      {children}
      {hint && <p className="text-xs text-muted-foreground">{hint}</p>}
      {error && <p role="alert" className="text-xs font-medium text-destructive">{error}</p>}
    </div>
  );
}

export function usePagedRows<T>(rows: T[], pageSize = 5) {
  const [page, setPage] = React.useState(1);
  const pageCount = Math.max(1, Math.ceil(rows.length / pageSize));
  const currentPage = Math.min(page, pageCount);
  const visibleRows = rows.slice((currentPage - 1) * pageSize, currentPage * pageSize);
  return { page: currentPage, setPage, pageCount, visibleRows };
}

export function formatAdminNumber(value: number, maximumFractionDigits = 0) {
  return new Intl.NumberFormat("en-US", { maximumFractionDigits }).format(value);
}

export function formatAdminCurrency(value: number) {
  return new Intl.NumberFormat("en-US", {
    style: "currency",
    currency: "USD",
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(value);
}

export function formatAdminTimestamp(value: string) {
  return new Intl.DateTimeFormat("en-US", {
    month: "short", day: "numeric", year: "numeric", hour: "2-digit", minute: "2-digit",
    hourCycle: "h23", timeZone: "UTC", timeZoneName: "short",
  }).format(new Date(value));
}

export function rowId(index: number) {
  return `row-${index + 1}`;
}
