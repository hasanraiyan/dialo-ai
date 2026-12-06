import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { Developers } from "@/components/live/developers";

const request = vi.fn();

vi.mock("@/components/live/session", () => ({
  useSession: () => ({
    api: { request },
    profile: { id: "u1", display_name: "Test", email: "t@example.com", picture_url: null, role: "user", status: "active" },
    googleClientId: "cid",
    broadcastSessionChange: vi.fn(),
  }),
}));

describe("Developers console", () => {
  it("submits Create key and displays the issued secret", async () => {
    request.mockImplementation(async (path: string, options?: { method?: string; body?: unknown }) => {
      if (path === "/projects" && !options?.method) return [{ id: "p1", name: "Default" }];
      if (path === "/gateway/devices") return [];
      if (path === "/projects/p1/devices") return [];
      if (path === "/projects/p1/api-keys" && !options?.method) return [];
      if (path === "/projects/p1/webhooks") return [];
      if (path === "/projects/p1/calls") return [];
      if (path === "/projects/p1/api-keys" && options?.method === "POST") {
        return { secret: "dialo_live_secret_123" };
      }
      return [];
    });

    const user = userEvent.setup();
    render(<Developers />);

    const keyInput = await screen.findByLabelText("Key name");
    await user.type(keyInput, "My Test Key");
    await user.click(screen.getByRole("button", { name: "Create key" }));

    await waitFor(() => {
      expect(request).toHaveBeenCalledWith("/projects/p1/api-keys", {
        method: "POST",
        body: {
          name: "My Test Key",
          scopes: ["devices:read"],
          device_id: null,
          expires_in_days: 90,
        },
      });
    });

    expect(await screen.findByDisplayValue("dialo_live_secret_123")).toBeInTheDocument();
  });
});
