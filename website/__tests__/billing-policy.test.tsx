import { fireEvent, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { LiveAdmin } from "@/components/live/admin";
import { ApiError } from "@/lib/live-api";

const session = vi.hoisted(() => ({ api: { request: vi.fn() }, profile: { role: "super_admin" } }));
vi.mock("@/components/live/session", () => ({ useSession: () => session }));

const policy = {
  version: 3,
  settings: {
    global_cap_usd: "0", provider_caps_usd: { alpha: "0.25" }, user_requests_per_minute: 60,
    model_requests_per_minute: 600, capability_requests_per_minute: 300,
    live_session_seconds: 240, history_retention_days: 30, trace_retention_days: 30,
  },
  starter: { amount_microcredits_exact: "0", expiry_days: null },
};

let latest = policy;
let failure: ApiError | undefined;

beforeEach(() => {
  latest = policy;
  failure = undefined;
  session.profile.role = "super_admin";
  session.api.request.mockReset().mockImplementation(async (path, options) => {
    if (path === "/admin/settings" && options?.method === "PATCH") {
      if (failure) throw failure;
      const { settings, starter } = options.body;
      return { version: latest.version + 1, settings, starter: { amount_microcredits_exact: starter.amount_microcredits, expiry_days: starter.expiry_days } };
    }
    if (path === "/admin/settings") return latest;
    if (path.startsWith("/admin/providers?")) return [
      { id: "alpha", display_name: "Alpha Provider" }, { id: "new-provider", display_name: "New Provider" },
    ];
    if (path === "/admin/flags") return { version: 3, flags: { chat: true } };
    if (path.startsWith("/admin/audit?")) return [
      { id: "event", actor_id: "actor-id", reason: "Approved startup limits", created_at: "2026-12-01T00:00:00Z", change: { version: 3 } },
    ];
    throw new Error("Unexpected API route");
  });
});

async function submit(user: ReturnType<typeof userEvent.setup>, reason: string) {
  await user.click(screen.getByRole("button", { name: "Save runtime settings" }));
  const confirmSave = screen.getByRole("button", { name: "Save runtime settings" });
  expect(confirmSave).toBeDisabled();
  await user.type(screen.getByLabelText("Reason", { exact: true }), reason);
  await user.click(confirmSave);
  const dialog = screen.getByRole("alertdialog");
  expect(dialog).toHaveTextContent("Lowering caps can block new spending");
  await user.click(within(dialog).getByRole("button", { name: "Confirm" }));
}

describe("live billing policy", () => {
  it("shows the effective policy and preserves exact units when saving changes", async () => {
    const user = userEvent.setup();
    render(<LiveAdmin section="settings" />);
    expect(screen.getAllByLabelText("Loading records").length).toBeGreaterThan(0);
    const starter = await screen.findByLabelText("Starter grant in microcredits");
    expect(starter).toHaveValue("0");
    const provider = await screen.findByLabelText("USD cap for Alpha Provider (alpha)");
    expect(provider).toHaveValue("0.25");
    const uncapped = screen.getByLabelText("USD cap for New Provider (new-provider)");
    expect(uncapped).toHaveValue("");
    fireEvent.change(starter, { target: { value: "9000000000000000000" } });
    fireEvent.change(screen.getByLabelText("Optional starter expiry in days"), { target: { value: "7" } });
    fireEvent.change(screen.getByLabelText("Global USD cap"), { target: { value: "0.0000000001" } });
    fireEvent.change(screen.getByLabelText("Requests per user per minute"), { target: { value: "18" } });
    fireEvent.change(provider, { target: { value: "" } });
    fireEvent.change(uncapped, { target: { value: "0" } });
    await submit(user, "Review fixture policy");
    expect(session.api.request).toHaveBeenCalledWith("/admin/settings", {
      method: "PATCH", body: {
        version: 3, reason: "Review fixture policy",
        settings: { ...policy.settings, global_cap_usd: "0.0000000001", user_requests_per_minute: 18, provider_caps_usd: { "new-provider": "0" } },
        starter: { amount_microcredits: "9000000000000000000", expiry_days: 7 },
      },
    });
    expect(await screen.findByText("Policy version 4 saved.")).toBeVisible();
    expect(await screen.findByText("Approved startup limits")).toBeVisible();
  });

  it("reloads the current version after 409 and requires explicit review before retry", async () => {
    const user = userEvent.setup();
    render(<LiveAdmin section="settings" />);
    const global = await screen.findByLabelText("Global USD cap");
    fireEvent.change(global, { target: { value: "2.1234567890" } });
    latest = { ...policy, version: 4, settings: { ...policy.settings, global_cap_usd: "1", model_requests_per_minute: 40 } };
    failure = new ApiError(409);
    await submit(user, "Try fixture update");
    const review = await screen.findByRole("button", { name: "Review my edits" });
    expect(within(screen.getByRole("alert")).getByRole("listitem")).toHaveTextContent(/Current:\s*1/);
    expect(global).toHaveValue("2.1234567890");
    expect(screen.getByRole("button", { name: "Save runtime settings" })).toBeDisabled();
    await user.click(review);
    expect(global).toHaveValue("2.1234567890");
    expect(screen.getByLabelText("Requests per model per minute")).toHaveValue("40");
    failure = undefined;
    await submit(user, "Review current version and retry");
    expect(await screen.findByText("Policy version 5 saved.")).toBeVisible();
  });

  it.each([0, 403, 422])("keeps the draft after save error %s", async (status) => {
    const user = userEvent.setup();
    render(<LiveAdmin section="settings" />);
    const global = await screen.findByLabelText("Global USD cap");
    fireEvent.change(global, { target: { value: "0.00000000001" } });
    expect(global).toHaveAttribute("aria-invalid", "true");
    expect(screen.getByRole("button", { name: "Save runtime settings" })).toBeDisabled();
    fireEvent.change(global, { target: { value: "1" } });
    failure = new ApiError(status);
    await submit(user, "Review fixture cap");
    expect(await screen.findByText(failure.message)).toBeVisible();
    expect(global).toHaveValue("1");
  });

  it("does not fetch or show policy controls for an Admin", () => {
    session.profile.role = "admin";
    render(<LiveAdmin section="settings" />);
    expect(screen.queryByLabelText("Global USD cap")).toBeNull();
    expect(session.api.request).not.toHaveBeenCalled();
  });
});
