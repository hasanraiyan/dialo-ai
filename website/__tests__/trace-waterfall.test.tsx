import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it } from "vitest";
import { MockWaterfall } from "@/components/dashboard/mock-waterfall";
import { mockTrace } from "@/lib/services/mock-trace";
import { buildTrace } from "@/lib/trace-tree";

describe("trace waterfall", () => {
  it("places out-of-order spans with overlapping siblings on one elapsed axis", () => {
    const tree = buildTrace(mockTrace("fixture").spans);
    expect(tree.duration).toBe(1000);
    expect(tree.nodes.get("run")?.children).toEqual(["tool", "inference", "skew"]);
    expect(tree.nodes.get("inference")?.children).toEqual(["provider"]);
    expect(tree.nodes.get("tool")!.start - tree.first).toBe(75);
    expect(tree.nodes.get("tool")!.end).toBeGreaterThan(tree.nodes.get("inference")!.start);
    expect(tree.nodes.get("missing")).toMatchObject({ parent: null, partial: true });
    expect(tree.nodes.get("skew")?.skew).toBe(true);
  });

  it("repairs cycles, handles deep nesting, and excludes malformed timing", () => {
    const template = mockTrace("fixture").spans[0];
    const spans = Array.from({ length: 10_000 }, (_, index) => ({
      ...template, span_id: String(index), parent_span_id: String((index + 1) % 10_000),
      started_at: "bad timestamp", ended_at: null,
    }));
    const tree = buildTrace(spans);
    expect(tree.roots).toHaveLength(1);
    expect(tree.nodes.get(tree.roots[0])?.partial).toBe(true);
    expect(tree.duration).toBeNull();
  });

  it("renders removed trace preview notice", () => {
    render(<MockWaterfall id="fixture" diagnostic />);
    expect(screen.getByText(/Trace preview fixture is no longer supported/)).toBeVisible();
  });
});
