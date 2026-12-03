"use client";

import { ChevronLeft, ChevronRight, Search } from "lucide-react";
import { useId, useState, type ReactNode } from "react";

import { DataTable, type DataTableColumn } from "@/components/patterns/data-table";
import { FormField } from "@/components/patterns/form-field";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { cn } from "@/lib/utils";

export function useListFilters<T extends Record<string, string>>(defaults: T) {
  const [filters, setFilters] = useState(defaults);
  const [page, setPage] = useState(1);

  function update(name: keyof T, value: string) {
    setFilters((previous) => ({ ...previous, [name]: value }));
    setPage(1);
  }

  function reset() {
    setFilters(defaults);
    setPage(1);
  }

  return {
    filters,
    hasFilters: Object.values(filters).some((value) => value !== ""),
    update,
    reset,
    page,
    setPage,
  };
}

export function matchesSearch(query: string, ...values: string[]): boolean {
  const needle = query.trim().toLowerCase();
  return values.some((value) => value.toLowerCase().includes(needle));
}

export function filterOptions(values: Iterable<string>) {
  return Array.from(new Set(values))
    .sort()
    .map((value) => ({ value, label: value }));
}

export function FilterBar({
  label,
  children,
  onReset,
  className,
}: {
  label: string;
  children: ReactNode;
  onReset?: () => void;
  className?: string;
}) {
  return (
    <section aria-label={label} className="rounded-xl border border-border bg-card p-4 sm:p-5">
      <div className={cn("grid min-w-0 grid-cols-1 gap-3 sm:grid-cols-2", className)}>
        {children}
      </div>
      {onReset && (
        <div className="mt-3 flex justify-end">
          <Button
            type="button"
            size="sm"
            variant="outline"
            className="h-9 rounded-md"
            onClick={onReset}
          >
            Clear filters
          </Button>
        </div>
      )}
    </section>
  );
}

export function SearchFilter({
  label,
  value,
  onChange,
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
}) {
  const id = useId();
  return (
    <FormField id={id} label={label} className="min-w-0">
      {(props) => (
        <div className="relative">
          <Search
            aria-hidden="true"
            className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground"
          />
          <Input
            {...props}
            type="search"
            value={value}
            onChange={(event) => onChange(event.target.value)}
            className="h-10 rounded-md pl-9 text-sm"
          />
        </div>
      )}
    </FormField>
  );
}

export function ChoiceFilter({
  label,
  allLabel,
  value,
  options,
  onChange,
}: {
  label: string;
  allLabel: string;
  value: string;
  options: ReadonlyArray<{ value: string; label: string }>;
  onChange: (value: string) => void;
}) {
  const id = useId();
  return (
    <FormField id={id} label={label} className="min-w-0">
      {(props) => (
        <NativeSelect
          {...props}
          className="w-full [&>select]:h-10 [&>select]:rounded-md [&>select]:text-sm"
          value={value}
          onChange={(event) => onChange(event.target.value)}
        >
          <NativeSelectOption value="">{allLabel}</NativeSelectOption>
          {options.map((option) => (
            <NativeSelectOption key={option.value} value={option.value}>
              {option.label}
            </NativeSelectOption>
          ))}
        </NativeSelect>
      )}
    </FormField>
  );
}

export function pageOf<T>(records: readonly T[], requestedPage: number, pageSize: number) {
  const pageCount = Math.max(1, Math.ceil(records.length / pageSize));
  const page = Math.min(requestedPage, pageCount);
  const start = (page - 1) * pageSize;
  const rows = records.slice(start, start + pageSize);
  return {
    rows,
    page,
    pageCount,
    first: start + 1,
    last: start + rows.length,
    total: records.length,
  };
}

export function ListPager({
  label,
  page,
  pageCount,
  first,
  last,
  total,
  onPageChange,
}: {
  label: string;
  page: number;
  pageCount: number;
  first: number;
  last: number;
  total: number;
  onPageChange: (page: number) => void;
}) {
  return (
    <div className="flex flex-wrap items-center justify-between gap-x-5 gap-y-3 px-1">
      <p role="status" className="text-sm tabular-nums text-muted-foreground">
        Showing {first}–{last} of {total}
      </p>
      {pageCount > 1 && (
        <nav aria-label={`${label} pagination`} className="flex items-center gap-2">
          <Button
            type="button"
            variant="outline"
            className="h-9 rounded-md"
            disabled={page === 1}
            onClick={() => onPageChange(page - 1)}
          >
            <ChevronLeft aria-hidden="true" />
            Previous
          </Button>
          <span className="min-w-9 text-center text-xs tabular-nums text-muted-foreground">
            {page} / {pageCount}
          </span>
          <Button
            type="button"
            variant="outline"
            className="h-9 rounded-md"
            disabled={page === pageCount}
            onClick={() => onPageChange(page + 1)}
          >
            Next
            <ChevronRight aria-hidden="true" />
          </Button>
        </nav>
      )}
    </div>
  );
}

export function RecordTable<T extends { id: string }>({
  caption,
  columns,
  rows,
  minWidth,
}: {
  caption: string;
  columns: ReadonlyArray<DataTableColumn<T>>;
  rows: ReadonlyArray<T>;
  minWidth: string;
}) {
  return (
    <div
      role="region"
      aria-label={`${caption} scroll area`}
      tabIndex={0}
      className="max-w-full min-w-0 overflow-x-auto rounded-xl border border-border bg-card focus-visible:outline-ring"
    >
      <DataTable
        caption={caption}
        columns={columns}
        rows={rows}
        getRowKey={(row) => row.id}
        className={cn(
          "overflow-visible rounded-none border-0 [&_[data-slot=table-container]]:overflow-visible",
          "[&_table]:text-sm [&_td]:px-3 [&_td]:py-3 [&_th]:bg-muted/35 [&_th]:px-3 [&_th]:text-xs",
          minWidth,
        )}
      />
    </div>
  );
}
