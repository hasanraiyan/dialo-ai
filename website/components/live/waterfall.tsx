"use client";

import { useMemo, useState, type ReactNode } from "react";
import { Minus, Plus } from "lucide-react";
import { buildTrace, type TraceDetail, type TraceSpan } from "@/lib/trace-tree";
import { credits } from "@/lib/live-api";
import { Button } from "@/components/ui/button";
import { Fields, date, metrics } from "./data";

export function Waterfall({ trace, content, controls }: {
  trace: TraceDetail; content?: ReadonlyMap<string, string>; controls?: ReactNode;
}) {
  return <TraceTree key={trace.trace_id} {...{ trace, content, controls }} />;
}

function TraceTree({ trace, content, controls }: {
  trace: TraceDetail; content?: ReadonlyMap<string, string>; controls?: ReactNode;
}) {
  const { nodes, roots, first, duration } = useMemo(() => buildTrace(trace.spans), [trace.spans]);
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());
  const [selection, setSelection] = useState<string>();
  const selected = selection ? nodes.get(selection)?.span : undefined;
  const stack = roots.toReversed().map((id) => ({ id, depth: 0 }));
  const rows = [];
  while (stack.length) {
    const { id, depth } = stack.pop()!;
    const node = nodes.get(id)!;
    const open = !collapsed.has(id);
    if (open) for (const child of node.children.toReversed()) stack.push({ id: child, depth: depth + 1 });
    const timing = duration !== null && !node.skew && Number.isFinite(node.start) && Number.isFinite(node.end);
    const offset = timing ? node.start - first : 0;
    const length = timing ? node.end - node.start : 0;
    rows.push(<li key={id} className="grid min-w-0 gap-1.5 border-t px-2 py-2 sm:grid-cols-2 sm:items-center">
      <div className="flex min-w-0 items-center" style={{ paddingInlineStart: Math.min(depth, 8) * 8 }}>
        {node.children.length > 0 && <Button size="icon-sm" variant="ghost" aria-expanded={open}
          aria-label={`${open ? "Collapse" : "Expand"} ${node.span.name}`}
          onClick={() => setCollapsed((previous) => {
            const next = new Set(previous);
            if (next.has(id)) next.delete(id); else next.add(id);
            return next;
          })}>{open ? <Minus aria-hidden="true" /> : <Plus aria-hidden="true" />}</Button>}
        <Button variant={selection === id ? "secondary" : "ghost"} aria-pressed={selection === id}
          className="h-auto min-w-0 justify-start text-left whitespace-normal [overflow-wrap:anywhere]"
          onClick={() => setSelection(id)}>{node.span.name}</Button>
      </div>
      <div className="min-w-0 space-y-1">
        <div className="relative h-2 rounded bg-muted" aria-hidden="true">
          {timing && <span className="absolute h-full rounded bg-primary" style={{
            left: `${offset / Math.max(duration ?? 0, 1) * 100}%`,
            width: `${length / Math.max(duration ?? 0, 1) * 100}%`,
            minWidth: 2,
          }} />}
        </div>
        <p className="text-xs text-muted-foreground">
          {timing ? `+${offset} ms · ${length} ms` : node.skew ? "Clock skew" : "Timing unavailable"}
          {" · "}{node.span.status}{node.partial ? " · Partial" : ""}
        </p>
      </div>
    </li>);
  }
  return <section className="min-w-0 space-y-3 rounded-lg border border-border bg-card p-4 sm:p-5" aria-label="Trace waterfall">
    <h2 className="font-semibold">Trace waterfall</h2>
    <p className="break-all text-sm text-muted-foreground">{trace.trace_id}</p>
    <p>{duration === null ? "Observed duration unavailable" : `Observed duration ${duration} ms`}
      {(trace.partial || [...nodes.values()].some((node) => node.partial || node.skew)) && " · Partial timing"}</p>
    {rows.length ? <ol aria-label="Span hierarchy">{rows}</ol> : <p>No spans available.</p>}
    {controls}
    {selected && <SpanInspector span={selected} content={content?.get(selected.span_id)} />}
  </section>;
}

function SpanInspector({ span, content }: { span: TraceSpan; content?: string }) {
  return <section className="space-y-2" aria-label="Span details">
    <Fields values={{
      Span: span.name, "Span ID": span.span_id, Parent: span.parent_span_id, Source: span.source,
      Start: date(span.started_at), End: date(span.ended_at), Status: span.status, Error: span.error_code,
      Provider: span.provider, Model: span.model,
      "Verified usage": metrics(span.verified_usage ?? null),
      "Reported usage": metrics(span.usage),
      "Charged credits": span.charged_microcredits == null ? "Unavailable" : credits(span.charged_microcredits),
    }} />
    <h3 className="font-semibold">Redacted input / output</h3>
    {content === undefined ? <p>Diagnostic content is unavailable. Access requires authorization and owner consent.</p>
      : <pre className="max-h-80 overflow-auto rounded-md border bg-muted/35 p-3 text-sm whitespace-pre-wrap [overflow-wrap:anywhere]">{content}</pre>}
  </section>;
}
