import * as React from "react";
import { AlertTriangle, Ban, Inbox } from "lucide-react";

import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Empty, EmptyDescription, EmptyHeader, EmptyMedia } from "@/components/ui/empty";
import { Skeleton } from "@/components/ui/skeleton";
import { cn } from "@/lib/utils";

export interface LoadingStateProps {
  label?: string;
  rows?: number;
  className?: string;
}

export function LoadingState({
  label = "Loading content...",
  rows = 3,
  className,
}: LoadingStateProps) {
  return (
    <div
      role="status"
      aria-live="polite"
      aria-busy="true"
      aria-label={label}
      className={cn(
        "space-y-3 rounded-xl border border-border bg-card p-4 sm:p-6",
        className
      )}
    >
      <p className="text-sm font-medium text-muted-foreground">{label}</p>
      {Array.from({ length: rows }).map((_, index) => (
        <Skeleton
          key={index}
          aria-hidden="true"
          className={cn("h-4", index === rows - 1 ? "w-2/3" : "w-full")}
        />
      ))}
    </div>
  );
}

export interface EmptyStateProps {
  title: string;
  description: string;
  actionLabel?: string;
  onAction?: () => void;
  className?: string;
}

export function EmptyState({
  title,
  description,
  actionLabel,
  onAction,
  className,
}: EmptyStateProps) {
  return (
    <Empty
      role="status"
      className={cn(
        "rounded-xl border border-dashed border-border bg-muted/20 px-4 py-8 sm:px-6 sm:py-10",
        className
      )}
    >
      <EmptyHeader>
        <EmptyMedia variant="icon" className="mb-1 size-10 rounded-lg bg-brand-subtle text-brand-ink">
          <Inbox className="size-5" aria-hidden="true" />
        </EmptyMedia>
        <h3 className="text-base font-semibold text-foreground">{title}</h3>
        <EmptyDescription className="text-sm leading-relaxed">{description}</EmptyDescription>
      </EmptyHeader>
      {actionLabel && onAction ? (
        <Button type="button" variant="outline" onClick={onAction}>
          {actionLabel}
        </Button>
      ) : null}
    </Empty>
  );
}

export interface ErrorStateProps {
  title?: string;
  message: string;
  retryLabel?: string;
  onRetry?: () => void;
  className?: string;
}

export function ErrorState({
  title = "Something went wrong",
  message,
  retryLabel = "Try again",
  onRetry,
  className,
}: ErrorStateProps) {
  return (
    <Alert
      className={cn(
        "flex flex-col items-start gap-4 rounded-xl border-destructive/40 bg-destructive/5 p-4 text-foreground sm:flex-row sm:items-center sm:justify-between sm:p-6",
        className
      )}
    >
      <div className="flex items-start gap-3">
        <AlertTriangle
          className="mt-0.5 size-5 shrink-0 text-destructive"
          aria-hidden="true"
        />
        <div className="min-w-0 [overflow-wrap:anywhere]">
          <h3 className="text-sm font-semibold">{title}</h3>
          <p className="mt-1 text-sm text-muted-foreground">{message}</p>
        </div>
      </div>
      {onRetry ? (
        <Button type="button" variant="outline" size="sm" onClick={onRetry}>
          {retryLabel}
        </Button>
      ) : null}
    </Alert>
  );
}

export interface DisabledStateProps {
  title: string;
  reason: string;
  children?: React.ReactNode;
  className?: string;
}

export function DisabledState({
  title,
  reason,
  children,
  className,
}: DisabledStateProps) {
  return (
    <section
      aria-label={title}
      data-disabled="true"
      className={cn(
        "rounded-xl border border-border bg-muted/40 p-5 opacity-75",
        className
      )}
    >
      <div className="flex items-start gap-3">
        <Ban
          className="mt-0.5 size-4 shrink-0 text-muted-foreground"
          aria-hidden="true"
        />
        <div className="space-y-1">
          <h3 className="text-sm font-semibold text-foreground">{title}</h3>
          <p className="text-xs text-muted-foreground">{reason}</p>
        </div>
      </div>
      {children ? (
        <fieldset disabled className="mt-4 border-0 p-0">
          {children}
        </fieldset>
      ) : null}
    </section>
  );
}
