export interface TraceSpan {
  span_id: string;
  parent_span_id: string | null;
  source: string;
  name: string;
  status: string;
  started_at: string | null;
  ended_at: string | null;
  duration_ms: number | null;
  offset_ms: number | null;
  model: string | null;
  provider: string | null;
  usage: Record<string, number> | null;
  verified_usage?: Record<string, number> | null;
  charged_microcredits?: string | null;
  error_code: string | null;
  correlation_id: string | null;
  partial: boolean;
  clock_skewed: boolean;
}

export interface TraceDetail {
  trace_id: string;
  partial: boolean;
  spans: TraceSpan[];
}

export interface TraceSummary {
  trace_id: string;
  updated_at: string;
  span_count: number;
  status: string;
}

export function buildTrace(spans: TraceSpan[]) {
  const nodes = new Map(spans.map((span) => {
    const start = span.started_at ? Date.parse(span.started_at) : NaN;
    const end = span.ended_at ? Date.parse(span.ended_at) : NaN;
    const skew = span.clock_skewed || end < start;
    return [span.span_id, {
      span, start, end, skew, parent: span.parent_span_id, children: [] as string[],
      partial: span.partial || !Number.isFinite(start) || !Number.isFinite(end),
    }];
  }));
  const visited = new Set<string>();
  for (const [id, node] of nodes) {
    if (node.parent && !nodes.has(node.parent)) {
      node.parent = null;
      node.partial = true;
    }
    const path = new Set<string>();
    let current: string | null = id;
    while (current && !visited.has(current)) {
      const ancestor = nodes.get(current);
      if (!ancestor) break;
      if (path.has(current)) {
        ancestor.parent = null;
        ancestor.partial = true;
        break;
      }
      path.add(current);
      current = ancestor.parent;
    }
    for (const entry of path) visited.add(entry);
  }
  const roots: string[] = [];
  let first = Infinity;
  let last = -Infinity;
  const ordered = [...nodes.values()].sort((a, b) =>
    (Number.isFinite(a.start) ? a.start : Infinity) - (Number.isFinite(b.start) ? b.start : Infinity)
      || a.span.span_id.localeCompare(b.span.span_id));
  for (const node of ordered) {
    const parent = node.parent ? nodes.get(node.parent) : undefined;
    (parent?.children ?? roots).push(node.span.span_id);
    if (Number.isFinite(node.start) && Number.isFinite(node.end) && !node.skew) {
      first = Math.min(first, node.start);
      last = Math.max(last, node.end);
    }
  }
  const duration = Number.isFinite(first) && Number.isFinite(last) ? last - first : null;
  return { nodes, roots, first, duration };
}
