"use client";

import { ArrowLeft, ArrowRight, ShieldCheck } from "lucide-react";
import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";

import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import type { DataTableColumn } from "@/components/patterns/data-table";
import { EmptyState, ErrorState } from "@/components/patterns/state-view";
import { Badge } from "@/components/ui/badge";
import { buttonVariants } from "@/components/ui/button";
import type { CloudHistoryItem, QueryOptions, WebsiteServices } from "@/lib/services";
import { cn } from "@/lib/utils";

import { useDashboard, useDashboardQuery } from "./dashboard-provider";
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

const HISTORY_FILTERS = { search: "", model: "" };
const BACK_CLASS = cn(buttonVariants({ variant: "outline" }), "h-10 gap-2 rounded-md");

function getPreferences(services: WebsiteServices, options: QueryOptions) {
  return services.account.getPreferences(options);
}

function getProfile(services: WebsiteServices, options: QueryOptions) {
  return services.account.getProfile(options);
}

function listHistory(services: WebsiteServices, options: QueryOptions) {
  return services.account.listCloudHistory(options);
}

function HistoryOff() {
  return (
    <section aria-labelledby="history-privacy-title" className="rounded-xl border border-border bg-card p-5 sm:p-7">
      <div className="grid gap-4 sm:grid-cols-[auto_1fr]">
        <div className="grid size-11 shrink-0 place-items-center rounded-lg bg-secondary text-foreground">
          <ShieldCheck aria-hidden="true" className="size-5" />
        </div>
        <div>
          <h2 id="history-privacy-title" className="text-lg font-semibold tracking-tight">Cloud history is off</h2>
          <p className="mt-2 max-w-xl text-sm leading-relaxed text-muted-foreground">
            Turning on Cloud history lets this preview show synthetic conversations.
            SIM transcripts, private memory, contacts, and recordings stay on your device.
          </p>
          <Link href="/dashboard/preferences" className={cn(BACK_CLASS, "mt-4")}>
            Manage history preference <ArrowRight aria-hidden="true" />
          </Link>
        </div>
      </div>
    </section>
  );
}

const historyColumns: ReadonlyArray<DataTableColumn<CloudHistoryItem>> = [
  {
    id: "title",
    header: "Conversation",
    cell: (row) => (
      <Link
        href={`/dashboard/conversations/${encodeURIComponent(row.id)}`}
        className="inline-flex max-w-72 items-center gap-2 rounded-sm whitespace-normal font-medium underline-offset-4 hover:underline"
      >
        {row.title} <ArrowRight aria-hidden="true" className="size-3.5 shrink-0 text-muted-foreground" />
      </Link>
    ),
  },
  { id: "model", header: "Model", cell: (row) => <span className="font-mono text-xs">{row.modelId}</span> },
  {
    id: "created",
    header: "Time (UTC)",
    cell: (row) => (
      <time dateTime={row.createdAt} className="text-xs tabular-nums">
        {formatTimestamp(row.createdAt)}
      </time>
    ),
  },
  { id: "tokens", header: "Tokens", align: "right", cell: (row) => <span className="tabular-nums">{formatCredits(row.tokenCount)}</span> },
];

function HistoryList() {
  const query = useDashboardQuery(listHistory);
  const { filters, hasFilters, update, reset, page, setPage } = useListFilters(HISTORY_FILTERS);

  return (
    <DashboardState
      query={query}
      label="conversation history"
      emptyTitle="No stored conversations"
      emptyDescription="Opted-in synthetic conversations appear here when available in this preview."
    >
      {(history) => {
        const results = history.filter((item) =>
          matchesSearch(filters.search, item.title, item.modelId) &&
          (!filters.model || item.modelId === filters.model),
        );
        const paged = pageOf(results, page, 5);

        return (
          <>
            <FilterBar
              label="Conversation filters"
              onReset={hasFilters ? reset : undefined}
              className="sm:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]"
            >
              <SearchFilter
                label="Search conversations"
                value={filters.search}
                onChange={(value) => update("search", value)}
              />
              <ChoiceFilter
                label="Model"
                allLabel="All models"
                options={filterOptions(history.map((item) => item.modelId))}
                value={filters.model}
                onChange={(value) => update("model", value)}
              />
            </FilterBar>
            {results.length ? (
              <>
                <RecordTable
                  caption="Cloud conversation history"
                  columns={historyColumns}
                  rows={paged.rows}
                  minWidth="min-w-[43rem]"
                />
                <ListPager label="Conversations" {...paged} onPageChange={setPage} />
              </>
            ) : (
                <EmptyState
                  title="No conversations match your filters"
                  description="Try another conversation title or model."
                />
            )}
          </>
        );
      }}
    </DashboardState>
  );
}

export function ConversationsView() {
  const preferences = useDashboardQuery(getPreferences);
  return (
    <>
      <DashboardHeading title="Conversations" description="Browse and manage conversations saved in this mock preview." />
      <DashboardState query={preferences} label="cloud history preference">
        {(data) => data.cloudHistoryOptIn ? <HistoryList /> : <HistoryOff />}
      </DashboardState>
    </>
  );
}

function ConversationDetail({ id, onDeleted }: { id: string; onDeleted: () => void }) {
  const { services } = useDashboard();
  const [pending, setPending] = useState(false);
  const [deleteError, setDeleteError] = useState<string>();
  const profile = useDashboardQuery(getProfile);
  const getConversation = useCallback(
    (source: WebsiteServices, options: QueryOptions) => source.account.getConversation(id, options),
    [id],
  );
  const detail = useDashboardQuery(getConversation);

  async function removeConversation() {
    if (profile.status !== "ready" || pending) return;
    setPending(true);
    setDeleteError(undefined);
    try {
      const result = await services.account.deleteConversation(profile.data.id, id);
      if (result.ok) onDeleted();
      else setDeleteError(result.error.message);
    } catch {
      setDeleteError("Unable to delete this mock conversation. Please try again.");
    } finally {
      setPending(false);
    }
  }

  return (
    <DashboardState query={detail} label="conversation detail">
      {(conversation) => (
        <>
          <section aria-labelledby="conversation-title" className="rounded-xl border border-border bg-card p-5 sm:p-6">
            <h2 id="conversation-title" className="text-xl font-semibold tracking-tight wrap-break-word">
              {conversation.title}
            </h2>
            <dl className="mt-4 grid gap-3 text-sm sm:grid-cols-3">
              <div className="space-y-1">
                <dt className="text-xs text-muted-foreground">Model</dt>
                <dd className="font-mono text-xs wrap-break-word">{conversation.modelId}</dd>
              </div>
              <div className="space-y-1">
                <dt className="text-xs text-muted-foreground">Created (UTC)</dt>
                <dd><time dateTime={conversation.createdAt}>{formatTimestamp(conversation.createdAt)}</time></dd>
              </div>
              <div className="space-y-1">
                <dt className="text-xs text-muted-foreground">Total tokens</dt>
                <dd className="tabular-nums">{formatCredits(conversation.tokenCount)}</dd>
              </div>
            </dl>
          </section>

          <section aria-labelledby="conversation-messages" className="space-y-4">
            <h2 id="conversation-messages" className="text-lg font-semibold tracking-tight">Saved messages</h2>
            {conversation.messages.length ? (
              <ol className="space-y-3">
                {conversation.messages.map((message) => (
                  <li key={message.id} className="rounded-xl border border-border bg-card p-4 sm:p-5">
                    <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
                      <Badge variant={message.role === "user" ? "secondary" : "outline"} className="rounded-full">
                        {message.role === "user" ? "You" : "Assistant"}
                      </Badge>
                      <time dateTime={message.createdAt} className="text-xs text-muted-foreground">
                        {formatTimestamp(message.createdAt)}
                      </time>
                    </div>
                    <p className="text-sm leading-relaxed wrap-break-word whitespace-pre-wrap">{message.text}</p>
                  </li>
                ))}
              </ol>
            ) : (
              <EmptyState title="No saved messages" description="The mock conversation has no message fixtures." />
            )}
          </section>

          <div className="flex flex-wrap items-center justify-between gap-4 rounded-xl border border-border bg-card p-5">
            <p className="max-w-md text-sm text-muted-foreground">Deletion removes this conversation from the current preview.</p>
            <ConfirmDialog
              triggerLabel="Delete conversation"
              triggerVariant="destructive"
              triggerDisabled={profile.status !== "ready" || pending}
              title="Delete this mock conversation?"
              description={`“${conversation.title}” will be removed from this preview's history.`}
              confirmLabel="Delete mock conversation"
              confirmVariant="destructive"
              confirmDisabled={pending}
              onConfirm={removeConversation}
            />
          </div>
          {profile.status === "error" && (
            <ErrorState message="Unable to verify the preview account for deletion." onRetry={profile.retry} />
          )}
          {deleteError && <ErrorState title="Deletion failed" message={deleteError} />}
        </>
      )}
    </DashboardState>
  );
}

export function ConversationView({ id }: { id: string }) {
  const preferences = useDashboardQuery(getPreferences);
  const { refresh } = useDashboard();
  const [deletedId, setDeletedId] = useState<string>();
  const deleted = deletedId === id;
  const back = useRef<HTMLAnchorElement>(null);

  useEffect(() => {
    if (deleted) back.current?.focus();
  }, [deleted]);

  function handleDeleted() {
    setDeletedId(id);
    refresh();
  }

  return (
    <>
      <DashboardHeading
        title="Conversation detail"
        actions={
          <Link ref={back} href="/dashboard/conversations" className={BACK_CLASS}>
            <ArrowLeft aria-hidden="true" /> Back to conversations
          </Link>
        }
      />
      {deleted ? (
        <EmptyState title="Mock conversation deleted" description="The conversation was removed from this preview's history." />
      ) : (
        <DashboardState query={preferences} label="cloud history preference">
          {(data) => data.cloudHistoryOptIn ? <ConversationDetail id={id} onDeleted={handleDeleted} /> : <HistoryOff />}
        </DashboardState>
      )}
    </>
  );
}
