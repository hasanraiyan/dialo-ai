"use client";

import { useEffect, useState, type ReactNode } from "react";
import { useSession } from "./session";
import { apiMessage, queryString } from "@/lib/live-api";
import { Button } from "@/components/ui/button";
import { DashboardHeading } from "@/components/dashboard/dashboard-primitives";
import { DataTable } from "@/components/patterns/data-table";
import { ErrorState, LoadingState } from "@/components/patterns/state-view";

export { DashboardHeading as Heading };

export function useData<T>(path: string, revision = 0) {
  const { api } = useSession();
  const [attempt, setAttempt] = useState(0);
  const key = JSON.stringify([path, revision, attempt]);
  const [result, setResult] = useState<{ key: string; data?: T; error?: string }>();
  useEffect(() => {
    const controller = new AbortController();
    void api.request<T>(path, { signal: controller.signal }).then((data) => {
      if (!controller.signal.aborted) setResult({ key, data });
    }).catch((error) => {
      if (!controller.signal.aborted) setResult({ key, error: apiMessage(error) });
    });
    return () => controller.abort();
  }, [api, key, path]);
  return { ...(result?.key === key ? result : {}), reload: () => setAttempt((value) => value + 1) };
}

export function Data<T>({ path, revision, children }: { path: string; revision?: number; children: (data: T) => ReactNode }) {
  const result = useData<T>(path, revision);
  if (result.error) return <ErrorState message={result.error} retryLabel="Retry" onRetry={result.reload} />;
  if (result.data === undefined) return <LoadingState label="Loading records" />;
  return children(result.data);
}

export function Records<T>({ path, revision, columns, row, rowKey, cursor = false }: {
  path: string; revision?: number; columns: string[]; row: (item: T) => ReactNode[];
  rowKey: (item: T) => string; cursor?: boolean;
}) {
  return <RecordPages key={path} {...{ path, revision, columns, row, rowKey, cursor }} />;
}

function RecordPages<T>({ path, revision, columns, row, rowKey, cursor }: {
  path: string; revision?: number; columns: string[]; row: (item: T) => ReactNode[];
  rowKey: (item: T) => string; cursor: boolean;
}) {
  const [pages, setPages] = useState<string[]>([]);
  const size = 25;
  const query = queryString({ limit: size, ...(cursor ? { before: pages.at(-1) } : { offset: pages.length * size }) });
  return <Data<T[] | { items: T[]; next_cursor: string | null }>
    path={path + (path.includes("?") ? "&" + query.slice(1) : query)} revision={revision}>
    {(data) => {
      const items = Array.isArray(data) ? data : data.items;
      const next = Array.isArray(data) ? items.length === size ? String(pages.length + 1) : null : data.next_cursor;
      return <>
        <RecordTable {...{ items, columns, row, rowKey }} />
        {(next || pages.length > 0) && <div role="group" aria-label="Record pages" className="flex flex-wrap items-center gap-2">
          <Button variant="outline" disabled={!pages.length} onClick={() => setPages(pages.slice(0, -1))}>Previous</Button>
          <Button variant="outline" disabled={!next} onClick={() => { if (next) setPages([...pages, next]); }}>Next</Button>
        </div>}
      </>;
    }}
  </Data>;
}

export function RecordTable<T>({ items, columns, row, rowKey }: {
  items: T[]; columns: string[]; row: (item: T) => ReactNode[]; rowKey: (item: T) => string;
}) {
  const rows = items.map((item) => ({ id: rowKey(item), cells: row(item) }));
  return <DataTable<{ id: string; cells: ReactNode[] }>
    caption={`${columns[0]} records`}
    columns={columns.map((label, index) => ({ id: label, header: label, cell: (item) => item.cells[index] }))}
    rows={rows}
    getRowKey={(item) => item.id}
    tableClassName="[&_td]:align-top [&_td]:whitespace-normal [&_td]:[overflow-wrap:anywhere]"
  />;
}

export function Fields({ values }: { values: Record<string, ReactNode> }) {
  return <dl className="grid min-w-0 gap-4 rounded-lg border border-border bg-card p-4 sm:grid-cols-2 sm:p-5">
    {Object.entries(values).map(([label, value]) => <div key={label} className="min-w-0">
      <dt className="text-sm text-muted-foreground">{label}</dt>
      <dd className="mt-0.5 text-sm font-medium [overflow-wrap:anywhere]">{value ?? "Unavailable"}</dd>
    </div>)}
  </dl>;
}

export function date(value: string | null) {
  if (!value) return "Unavailable";
  const timestamp = new Date(value);
  return Number.isFinite(timestamp.getTime()) ? timestamp.toLocaleString() : "Unavailable";
}

export function metrics(values: Record<string, string | number> | null, suffix = "") {
  return values ? Object.entries(values).map(([unit, value]) => `${value}${suffix} / ${unit.replaceAll("_", " ")}`).join(", ") : "Unavailable";
}
