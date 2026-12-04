import { fireEvent, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { LiveAdmin } from "@/components/live/admin";
import { ApiError } from "@/lib/live-api";

const session = vi.hoisted(() => ({ api: { request: vi.fn() }, profile: { role: "admin" } }));
vi.mock("@/components/live/session", () => ({ useSession: () => session }));

const provider = {
  id: "compatible-test",
  display_name: "Compatible Test Provider",
  adapter: "openai-compatible",
  base_url: "https://providers.example.test/v1",
  live_url: null,
  enabled: false,
  capabilities: ["chat", "chat_streaming"],
  credential_status: "ready",
};
const credential = { id: "demo", label: "Primary key", priority: 10, enabled: true, revoked: false, masked: "••••4321", cooldown_until: null };
const path = "/admin/providers/" + provider.id;

beforeEach(() => {
  session.profile.role = "admin";
  session.api.request.mockReset().mockImplementation(async (url: string) => {
    if (url.startsWith("/admin/providers?")) return [provider];
    if (url === path) return provider;
    if (url.startsWith(path + "/credentials?")) return [credential];
    throw new Error("Unexpected route " + url);
  });
});

async function openProvider(user: ReturnType<typeof userEvent.setup>) {
  render(<LiveAdmin section="providers" />);
  await user.click(await screen.findByRole("button", { name: "Open provider" }));
  await screen.findByRole("heading", { name: provider.display_name });
}

async function openRotateDialog(user: ReturnType<typeof userEvent.setup>) {
  await user.click(screen.getByRole("tab", { name: "Credentials" }));
  expect(await screen.findByText(/••••4321/)).toBeVisible();
  await user.click(screen.getByRole("button", { name: `Actions for ${credential.label}` }));
  await user.click(await screen.findByRole("menuitem", { name: "Rotate credential" }));
  return screen.getByRole("dialog");
}

async function confirmDialog(user: ReturnType<typeof userEvent.setup>, dialog: HTMLElement, action: string, reason: string) {
  const button = within(dialog).getByRole("button", { name: action });
  expect(button).toBeDisabled();
  await user.type(within(dialog).getByLabelText(/Reason/), reason);
  expect(button).toBeEnabled();
  await user.click(button);
}

describe("live provider management", () => {
  it("hides privileged settings and shows a safe error when a provider probe fails", async () => {
    const user = userEvent.setup();
    const data = session.api.request.getMockImplementation()!;
    session.api.request.mockImplementation(async (url, options) => {
      if (url === path + "/test-connection") throw new ApiError(422);
      return data(url, options);
    });
    await openProvider(user);
    expect(screen.queryByRole("button", { name: "Add provider" })).toBeNull();
    expect(screen.queryByRole("button", { name: "Configure provider" })).toBeNull();
    expect(screen.queryByRole("tab", { name: "Credentials" })).toBeNull();
    expect(session.api.request.mock.calls.some(([url]) => String(url).startsWith(path + "/credentials"))).toBe(false);
    await user.click(screen.getByRole("tab", { name: "Discovery" }));
    await user.click(screen.getByRole("button", { name: "Test connection" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Dialo Cloud rejected the submitted values.");
  });

  it("submits a write-only rotation after confirmation and clears the entered key", async () => {
    const user = userEvent.setup();
    session.profile.role = "super_admin";
    const data = session.api.request.getMockImplementation()!;
    session.api.request.mockImplementation(async (url, options) => {
      if (url === path + "/credentials/demo/rotate") return { ...credential, masked: "••••6789" };
      return data(url, options);
    });
    await openProvider(user);
    const dialog = await openRotateDialog(user);
    const secret = within(dialog).getByLabelText(/Provider API key/);
    expect(secret).toHaveAttribute("type", "password");
    expect(secret).toHaveValue("");
    fireEvent.change(secret, { target: { value: "fixture-only-rotated-key" } });
    await confirmDialog(user, dialog, "Rotate credential", "Replace fixture key");
    expect(session.api.request).toHaveBeenCalledWith(path + "/credentials/demo/rotate", {
      method: "POST", body: { key: "fixture-only-rotated-key", reason: "Replace fixture key" },
    });
    expect(await screen.findByText("Change recorded.")).toBeVisible();
    expect(secret).toHaveValue("");
    expect(screen.queryByText("fixture-only-rotated-key")).toBeNull();
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
  });

  it("clears an unsubmitted provider key when the operation is cancelled", async () => {
    const user = userEvent.setup();
    session.profile.role = "super_admin";
    await openProvider(user);
    const dialog = await openRotateDialog(user);
    const secret = within(dialog).getByLabelText(/Provider API key/);
    fireEvent.change(secret, { target: { value: "fixture-only-cancelled-key" } });

    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    expect(screen.queryByLabelText(/Provider API key/)).toBeNull();

    await user.click(screen.getByRole("button", { name: `Actions for ${credential.label}` }));
    await user.click(await screen.findByRole("menuitem", { name: "Rotate credential" }));
    expect(screen.getByLabelText(/Provider API key/)).toHaveValue("");
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);
  });

  it("clears an entered key when its credential editor unmounts", async () => {
    const user = userEvent.setup();
    session.profile.role = "super_admin";
    const { unmount } = render(<LiveAdmin section="providers" />);
    await user.click(await screen.findByRole("button", { name: "Open provider" }));
    await screen.findByRole("heading", { name: provider.display_name });
    const dialog = await openRotateDialog(user);
    const secret = within(dialog).getByLabelText(/Provider API key/);
    fireEvent.change(secret, { target: { value: "fixture-only-unmounted-key" } });

    unmount();
    expect(secret).toHaveValue("");
    expect(screen.queryByLabelText(/Provider API key/)).toBeNull();
  });

  it("previews paginated models and imports only the explicitly selected drafts", async () => {
    const user = userEvent.setup();
    const data = session.api.request.getMockImplementation()!;
    session.api.request.mockImplementation(async (url, options) => {
      if (url === path + "/discover") {
        if (options.body.cursor) return { models: [{ upstream_id: "org/second", display_name: "Second model" }], next_cursor: null };
        return { models: [{ upstream_id: "org/first", display_name: "First model" }], next_cursor: "fixture-cursor" };
      }
      if (url === path + "/import") return [{ id: "compatible-test-org-second" }];
      return data(url, options);
    });
    await openProvider(user);
    await user.click(screen.getByRole("tab", { name: "Discovery" }));
    await user.click(screen.getByRole("button", { name: "Fetch models" }));
    expect(await screen.findByRole("checkbox", { name: /First model/ })).toBeVisible();
    expect(screen.queryByRole("button", { name: /Import selected/ })).toBeNull();
    await user.click(screen.getByRole("button", { name: "Next models" }));
    await user.click(await screen.findByRole("checkbox", { name: /Second model/ }));
    await user.click(screen.getByRole("button", { name: "Import selected (1)" }));
    const dialog = screen.getByRole("dialog");
    await confirmDialog(user, dialog, "Import selected (1)", "Validate selection");
    expect(session.api.request).toHaveBeenCalledWith(path + "/discover", expect.objectContaining({
      method: "POST", body: { cursor: "fixture-cursor", limit: 25 },
    }));
    expect(session.api.request).toHaveBeenCalledWith(path + "/import", {
      method: "POST", body: { reason: "Validate selection", models: [{ id: "compatible-test-org-second", upstream_id: "org/second", display_name: "Second model" }] },
    });
    expect(await screen.findByText(/Imported compatible-test-org-second/)).toBeVisible();
  });
});
