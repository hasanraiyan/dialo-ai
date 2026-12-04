import * as React from "react";

import {
  EmptyState,
  ErrorState,
  LoadingState,
} from "@/components/patterns/state-view";
import {
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { cn } from "@/lib/utils";

export interface DataTableColumn<T> {
  id: string;
  header: string;
  cell: (row: T) => React.ReactNode;
  align?: "left" | "right";
  className?: string;
}

export interface DataTableProps<T> {
  caption: string;
  columns: ReadonlyArray<DataTableColumn<T>>;
  rows: ReadonlyArray<T>;
  getRowKey: (row: T) => string;
  status?: "ready" | "loading" | "empty" | "error";
  emptyTitle?: string;
  emptyDescription?: string;
  errorMessage?: string;
  onRetry?: () => void;
  className?: string;
  tableClassName?: string;
}

export function DataTable<T>({
  caption,
  columns,
  rows,
  getRowKey,
  status = "ready",
  emptyTitle = "No records found",
  emptyDescription = "There are no items to display right now.",
  errorMessage = "Unable to load table records.",
  onRetry,
  className,
  tableClassName,
}: DataTableProps<T>) {
  if (status === "loading") {
    return <LoadingState label={`Loading ${caption}`} rows={4} className={className} />;
  }

  if (status === "error") {
    return <ErrorState message={errorMessage} onRetry={onRetry} className={className} />;
  }

  if (status === "empty" || rows.length === 0) {
    return (
      <EmptyState
        title={emptyTitle}
        description={emptyDescription}
        className={className}
      />
    );
  }

  return (
    <div
      className={cn(
        "max-w-full min-w-0 rounded-xl border border-border bg-card",
        className
      )}
    >
      <Table scrollLabel={`${caption} scroll area`} className={tableClassName}>
        <TableCaption className="sr-only">{caption}</TableCaption>
        <TableHeader>
          <TableRow>
            {columns.map((column) => (
              <TableHead
                key={column.id}
                scope="col"
                className={cn(
                  column.align === "right" && "text-right",
                  column.className
                )}
              >
                {column.header}
              </TableHead>
            ))}
          </TableRow>
        </TableHeader>
        <TableBody>
          {rows.map((row) => (
            <TableRow key={getRowKey(row)}>
              {columns.map((column) => (
                <TableCell
                  key={column.id}
                  className={cn(
                    column.align === "right" && "text-right",
                    column.className
                  )}
                >
                  {column.cell(row)}
                </TableCell>
              ))}
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  );
}
