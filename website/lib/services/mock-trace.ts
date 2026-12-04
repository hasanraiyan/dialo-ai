import type { TraceDetail, TraceSpan } from "@/lib/trace-tree";

const epoch = Date.parse("2026-01-16T12:00:00Z");

function span(id: string, parent: string | null, name: string, start: number | null, end: number | null,
  fields?: Partial<TraceSpan>): TraceSpan {
  return {
    span_id: id, parent_span_id: parent, name, source: "android", status: "ok",
    started_at: start === null ? null : new Date(epoch + start).toISOString(),
    ended_at: end === null ? null : new Date(epoch + end).toISOString(),
    offset_ms: start, duration_ms: start === null || end === null || end < start ? null : end - start,
    model: null, provider: null, usage: null, error_code: null, correlation_id: null,
    partial: start === null || end === null, clock_skewed: start !== null && end !== null && end < start,
    ...fields,
  };
}

export function mockTrace(id: string): TraceDetail {
  return { trace_id: id, partial: true, spans: [
    span("provider", "inference", "Provider generation", 250, 780, { source: "backend", provider: "gemini", model: "fixture-model" }),
    span("run", null, "Android agent run", 0, 1_000),
    span("tool", "run", "Local tool", 75, 400),
    span("inference", "run", "Cloud inference", 200, 900, {
      source: "backend", provider: "gemini", model: "fixture-model", verified_usage: { input_token: 250, output_token: 40 },
      charged_microcredits: "15000",
    }),
    span("missing", "unreceived", "Partial Android span", 660, null),
    span("skew", "run", "Skewed device clock", 500, 450),
  ] };
}
