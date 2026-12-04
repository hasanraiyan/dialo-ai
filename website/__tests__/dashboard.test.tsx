import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";

import { ModelsView, TransactionsView, UsageView } from "@/components/dashboard/activity-views";
import {
  AccountView,
  PreferencesView,
  ProfileView,
  SessionsView,
  SignInView,
  TracesView,
} from "@/components/dashboard/dashboard-account";
import { DashboardChrome } from "@/components/dashboard/dashboard-chrome";
import { CreditsView, DashboardOverview } from "@/components/dashboard/dashboard-overview";
import { ConversationsView, ConversationView } from "@/components/dashboard/history-views";
import { ThemeProvider } from "@/components/providers/theme-provider";
import { createMockServices } from "@/lib/services";

vi.mock("next/navigation", async (importOriginal) => ({
  ...await importOriginal<typeof import("next/navigation")>(),
  usePathname: () => "/dashboard",
}));

function preview(view: ReactNode, services = createMockServices()) {
  const wrap = (content: ReactNode) => (
    <ThemeProvider>
      <DashboardChrome services={services}>{content}</DashboardChrome>
    </ThemeProvider>
  );
  const result = render(wrap(view));
  return { show: (content: ReactNode) => result.rerender(wrap(content)), services };
}

describe("dashboard catalogue and activity", () => {
  it("combines model search, provider, capability, status, and price units", async () => {
    const user = userEvent.setup();
    preview(<ModelsView />);

    await screen.findByRole("heading", { name: "Gemini 2.5 Flash" });
    expect(screen.getAllByText("credits / 1K tokens")).toHaveLength(3);
    expect(screen.getByText("credits / minute")).toBeVisible();
    expect(screen.getByText("credits / image")).toBeVisible();
    await user.selectOptions(screen.getByLabelText("Provider"), "Google Gemini");
    expect(screen.queryByRole("heading", { name: "GPT-4o Mini" })).not.toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText("Capability"), "image");
    expect(screen.getByRole("heading", { name: "Imagen 3 Fast" })).toBeVisible();
    await user.selectOptions(screen.getByLabelText("Status"), "disabled");
    expect(screen.getByText("No models match your filters")).toBeVisible();
    await user.click(screen.getByRole("button", { name: "Clear filters" }));
    await user.type(screen.getByLabelText("Search models"), "Beta Hold");
    const model = screen.getByRole("heading", { name: "Gemini 2.5 Pro (Beta Hold)" });
    expect(model).toBeVisible();
    const card = model.closest("article");
    if (!card) throw new Error("Expected a model card");
    expect(within(card).getByText("Disabled")).toBeVisible();
  });

  it("changes usage page, searches actual rows, and filters by inclusive UTC date", async () => {
    const user = userEvent.setup();
    preview(<UsageView />);

    await screen.findByText("req_demo_01");
    expect(screen.getByText("2 images")).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Time (UTC)" })).toBeVisible();
    expect(screen.getAllByRole("row")).toHaveLength(6);
    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(screen.getByText("req_demo_06")).toBeVisible();
    expect(screen.queryByText("req_demo_01")).not.toBeInTheDocument();
    await user.type(screen.getByLabelText("Search requests"), "req_demo_14");
    expect(screen.getByText("req_demo_14")).toBeVisible();
    expect(screen.getByText("4,000 tokens")).toBeVisible();
    expect(screen.queryByRole("button", { name: "Next" })).not.toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Clear filters" }));
    fireEvent.change(screen.getByLabelText("From date (UTC)"), { target: { value: "2026-12-03" } });
    fireEvent.change(screen.getByLabelText("To date (UTC)"), { target: { value: "2026-12-03" } });
    expect(screen.getByText("req_demo_01")).toBeVisible();
    expect(screen.queryByText("req_demo_03")).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("To date (UTC)"), { target: { value: "2026-12-02" } });
    expect(screen.getByRole("alert")).toHaveTextContent("The end date must be on or after the start date.");
  });

  it("paginates transaction rows and filters to the starter grant", async () => {
    const user = userEvent.setup();
    preview(<TransactionsView />);

    await screen.findByText("txn_demo_01");
    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(screen.queryByText("txn_demo_01")).not.toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText("Transaction type"), "starter_grant");
    expect(screen.getByText("txn_demo_grant")).toBeVisible();
    expect(screen.getByText("+1,000")).toBeVisible();
    expect(screen.getAllByRole("row")).toHaveLength(2);
    expect(screen.queryByRole("button", { name: "Next" })).not.toBeInTheDocument();
  });

  it("shows loading, empty, and recoverable error scenarios", async () => {
    const user = userEvent.setup();
    preview(<UsageView />);
    await screen.findByText("req_demo_01");
    const scenario = screen.getByLabelText("Preview data");

    await user.selectOptions(scenario, "loading");
    expect(screen.getByLabelText("Loading request usage")).toHaveAttribute("aria-busy", "true");
    expect(screen.queryByText("req_demo_01")).not.toBeInTheDocument();
    await user.selectOptions(scenario, "empty");
    expect(await screen.findByText("No usage fixtures")).toBeVisible();
    await user.selectOptions(scenario, "error");
    expect(await screen.findByRole("alert")).toHaveTextContent("Unable to load mock usage.");
    await user.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("req_demo_01")).toBeVisible();
  });
});

describe("dashboard account overview and settings", () => {
  it("renders the overview and distinguishes credit allocations, with retryable states", async () => {
    const user = userEvent.setup();
    const { show } = preview(<DashboardOverview />);
    const balance = await screen.findByRole("region", { name: "Credit balance" });
    expect(screen.getByText("Amina Rahman")).toBeVisible();
    expect(screen.getByRole("link", { name: "View profile" })).toHaveAttribute("href", "/dashboard/profile");
    expect(within(balance).getAllByText("840").length).toBeGreaterThan(0);
    expect(within(balance).getByText("Reserved credits")).toBeVisible();
    expect(within(balance).getByText("24")).toBeVisible();
    expect(within(balance).getByText("Used credits")).toBeVisible();
    expect(within(balance).getByText("136")).toBeVisible();
    expect(within(balance).getByText(/1,000/)).toBeVisible();

    const scenario = screen.getByLabelText("Preview data");
    await user.selectOptions(scenario, "loading");
    expect(screen.getByLabelText("Loading dashboard overview")).toBeVisible();
    await user.selectOptions(scenario, "empty");
    expect(await screen.findByText("No overview activity")).toBeVisible();
    await user.selectOptions(scenario, "error");
    expect(await screen.findByRole("alert")).toBeVisible();
    await user.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByRole("region", { name: "Credit balance" })).toBeVisible();

    show(<CreditsView />);
    expect(await screen.findByRole("heading", { name: "Credits" })).toBeVisible();
    expect(await screen.findByText("Credits held for in-progress requests until they settle.")).toBeVisible();
    await user.selectOptions(scenario, "empty");
    expect(await screen.findByText("No credit balance")).toBeVisible();
  });

  it("keeps privacy choices independent across navigation and hides history again after opting out", async () => {
    const user = userEvent.setup();
    const { show } = preview(<PreferencesView />);
    const history = await screen.findByRole("switch", { name: "Cloud conversation history" });
    const trace = screen.getByRole("switch", { name: "Trace content" });
    expect(history).not.toBeChecked();
    expect(trace).not.toBeChecked();

    await user.click(trace);
    await waitFor(() => expect(screen.getByRole("switch", { name: "Trace content" })).toBeChecked());
    expect(screen.getByRole("switch", { name: "Cloud conversation history" })).not.toBeChecked();
    await user.click(screen.getByRole("switch", { name: "Cloud conversation history" }));
    await waitFor(() => expect(screen.getByRole("switch", { name: "Cloud conversation history" })).toBeChecked());
    show(<ConversationsView />);
    expect(await screen.findByRole("link", { name: "Plan a weekend reading list" })).toBeVisible();
    show(<PreferencesView />);
    expect(await screen.findByRole("switch", { name: "Trace content" })).toBeChecked();
    await user.click(screen.getByRole("switch", { name: "Cloud conversation history" }));
    await waitFor(() => expect(screen.getByRole("switch", { name: "Cloud conversation history" })).not.toBeChecked());
    show(<ConversationView id="hist_01" />);
    expect(await screen.findByText("Cloud history is off")).toBeVisible();
  });

  it("marks the current session and changes only the confirmed secondary session", async () => {
    const user = userEvent.setup();
    const { services } = preview(<SessionsView />);
    expect(await screen.findByText("Current device")).toBeVisible();
    const revoke = await screen.findByRole("button", { name: "Revoke Dialo on Pixel 8" });
    await user.click(revoke);
    const dialog = screen.getByRole("alertdialog");
    await user.click(within(dialog).getByRole("button", { name: "Cancel" }));
    expect(screen.getByRole("button", { name: "Revoke Dialo on Pixel 8" })).toBeVisible();
    await user.click(screen.getByRole("button", { name: "Revoke Dialo on Pixel 8" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Revoke session" }));
    await waitFor(() => expect(screen.queryByRole("button", { name: "Revoke Dialo on Pixel 8" })).not.toBeInTheDocument());
    expect(await services.account.listSessions()).toMatchObject({
      ok: true,
      data: expect.arrayContaining([
        expect.objectContaining({ deviceLabel: "Chrome on Windows", current: true, status: "active" }),
        expect.objectContaining({ deviceLabel: "Dialo on Pixel 8", status: "revoked" }),
      ]),
    });
  });

  it("renders profile and trace waterfall and only rehearses real account actions", async () => {
    const user = userEvent.setup();
    const { show, services } = preview(<ProfileView />);
    expect(await screen.findByText("amina.demo@dialo.example")).toBeVisible();
    const before = await services.account.getProfile();
    show(<TracesView />);
    await user.click((await screen.findAllByRole("button", { name: "Inspect" }))[0]);
    expect(screen.getByRole("region", { name: "Trace waterfall" })).toBeVisible();
    expect(await screen.findByText("req_demo_01")).toBeVisible();
    show(<AccountView />);
    expect(await screen.findByRole("button", { name: /^Delete account$/ })).toBeDisabled();
    await user.click(screen.getByRole("button", { name: "Preview deletion confirmation" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Confirm preview" }));
    expect(await screen.findByText(/Confirmation preview completed/)).toBeVisible();
    expect(await services.account.getProfile()).toEqual(before);

    show(<SignInView />);
    expect(screen.getByRole("button", { name: "Continue with Google" })).toBeDisabled();
    expect(screen.getByRole("link", { name: "Open dashboard preview" })).toHaveAttribute("href", "/dashboard");
  });
});

describe("conversation preview", () => {
  it("hides lists and direct conversation details before opt-in", async () => {
    const { show } = preview(<ConversationsView />);
    expect(await screen.findByText("Cloud history is off")).toBeVisible();
    expect(screen.queryByText("Plan a weekend reading list")).not.toBeInTheDocument();
    show(<ConversationView id="hist_01" />);
    expect(await screen.findByText("Cloud history is off")).toBeVisible();
    expect(screen.queryByText("Saved messages")).not.toBeInTheDocument();
  });

  it("supports opted-in conversation filtering, keyboard confirmation and local deletion", async () => {
    const user = userEvent.setup();
    const services = createMockServices();
    await services.account.updateHistoryOptIn(true);
    const { show } = preview(<ConversationsView />, services);
    expect(await screen.findByRole("link", { name: "Plan a weekend reading list" })).toHaveAttribute("href", "/dashboard/conversations/hist_01");
    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(screen.queryByRole("link", { name: "Plan a weekend reading list" })).not.toBeInTheDocument();
    await user.type(screen.getByLabelText("Search conversations"), "reading list");
    expect(screen.getByRole("link", { name: "Plan a weekend reading list" })).toBeVisible();

    show(<ConversationView id="hist_01" />);
    expect(await screen.findByText(/Start with a short novel/)).toBeVisible();
    const trigger = await screen.findByRole("button", { name: "Delete conversation" });
    trigger.focus();
    await user.keyboard("{Enter}");
    const dialog = await screen.findByRole("alertdialog");
    expect(within(dialog).getByRole("button", { name: "Cancel" })).toBeVisible();
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument());
    expect(trigger).toHaveFocus();
    expect(screen.getByText(/Start with a short novel/)).toBeVisible();

    await user.keyboard("{Enter}");
    await user.click(await screen.findByRole("button", { name: "Delete mock conversation" }));
    expect(await screen.findByText("Mock conversation deleted")).toBeVisible();
    await waitFor(() => expect(screen.getByRole("link", { name: "Back to conversations" })).toHaveFocus());
    show(<ConversationsView />);
    expect(await screen.findByRole("link", { name: "Outline a product update" })).toBeVisible();
    expect(screen.queryByRole("link", { name: "Plan a weekend reading list" })).not.toBeInTheDocument();
  });
});
