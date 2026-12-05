import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { LiveAdmin } from "@/components/live/admin";

const session = vi.hoisted(() => ({ api: { request: vi.fn() }, profile: { role: "super_admin" } }));
vi.mock("@/components/live/session", () => ({ useSession: () => session }));

beforeEach(() => {
  session.profile.role = "super_admin";
  session.api.request.mockReset().mockImplementation(async (path, options) => {
    if (path === "/admin/flags" && options?.method === "PUT") {
      return { version: 4, flags: options.body.flags };
    }
    if (path === "/admin/flags") return { version: 3, flags: { chat: true, live: false } };
    if (path.startsWith("/admin/usage")) {
      return [{
        id: "req_1",
        user_id: "usr_1",
        model_id: "llm",
        provider_id: "llm",
        state: "settled",
        capability: "chat",
        price_id: "p1",
        usage: { input_token: 10, output_token: 20 },
        actual_cost: "0.001",
        charged: "1000",
        created_at: "2026-12-01T00:00:00Z",
      }];
    }
    throw new Error("Unexpected API route " + path);
  });
});

describe("live admin settings and usage", () => {
  it("restricts feature flags to super_admin", () => {
    session.profile.role = "admin";
    render(<LiveAdmin section="settings" />);
    expect(screen.getByText("Settings and feature flags require Super Admin access.")).toBeVisible();
  });

  it("loads and saves feature flags without billing policy or USD cap clutter", async () => {
    const user = userEvent.setup();
    render(<LiveAdmin section="settings" />);

    const chatCheckbox = await screen.findByRole("checkbox", { name: /chat/i });
    expect(chatCheckbox).toBeChecked();
    expect(screen.queryByLabelText("Global USD cap")).toBeNull();
    expect(screen.queryByText("Billing policy audit history")).toBeNull();

    await user.click(chatCheckbox);
    await user.click(screen.getByRole("button", { name: "Save feature flags" }));
    await user.type(screen.getByLabelText("Reason", { exact: true }), "Toggle chat flag for demo");
    await user.click(screen.getByRole("button", { name: "Save feature flags" }));
    const dialog = screen.getByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Confirm" }));

    expect(session.api.request).toHaveBeenCalledWith("/admin/flags", {
      method: "PUT",
      body: { reason: "Toggle chat flag for demo", version: 3, flags: { chat: false, live: false } },
    });
  });

  it("renders usage without spend caps or manual reconcile controls", async () => {
    render(<LiveAdmin section="usage" />);
    expect(await screen.findByText("req_1")).toBeVisible();
    expect(screen.queryByRole("button", { name: "Reconcile" })).toBeNull();
    expect(session.api.request.mock.calls.some(([url]) => String(url).startsWith("/admin/spend"))).toBe(false);
  });
});
