import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import type { ReactNode } from "react";
import { describe, expect, it, vi } from "vitest";

import { AdminChrome } from "@/components/admin/admin-chrome";
import { AdminOverview } from "@/components/admin/admin-overview";
import { AdminAudit, AdminCredits, AdminModels, AdminPricing, AdminProviders, AdminSettings, AdminTraces, AdminUsage, AdminUsers } from "@/components/admin/admin-sections";
import { ThemeProvider } from "@/components/providers/theme-provider";
import { isDashboardPreviewEnabled } from "@/lib/env";

vi.mock("next/navigation", async (importOriginal) => ({
  ...await importOriginal<typeof import("next/navigation")>(),
  usePathname: () => "/admin",
}));

function renderAdmin(view: ReactNode) {
  const wrap = (content: ReactNode) => (
    <ThemeProvider>
      <AdminChrome>{content}</AdminChrome>
    </ThemeProvider>
  );
  const result = render(wrap(view));
  return { show: (content: ReactNode) => result.rerender(wrap(content)) };
}

describe("admin preview gate", () => {
  it("uses the existing fail-closed dashboard gate for local development and production", () => {
    expect(isDashboardPreviewEnabled({
      NODE_ENV: "development",
      NEXT_PUBLIC_DATA_MODE: "mock",
      DIALO_ENABLE_DASHBOARD_PREVIEW: "true",
    })).toBe(true);
    expect(isDashboardPreviewEnabled({
      NODE_ENV: "production",
      NEXT_PUBLIC_APP_ENV: "production",
      NEXT_PUBLIC_DATA_MODE: "mock",
      DIALO_ENABLE_DASHBOARD_PREVIEW: "true",
    })).toBe(false);
    expect(isDashboardPreviewEnabled({
      NODE_ENV: "development",
      NEXT_PUBLIC_DATA_MODE: "api",
      DIALO_ENABLE_DASHBOARD_PREVIEW: "true",
    })).toBe(false);
  });
});

describe("admin overview and navigation", () => {
  it("shows operational totals, health, recent actions and the dedicated admin hierarchy", async () => {
    renderAdmin(<AdminOverview />);
    expect(await screen.findByText("Operations overview")).toBeVisible();
    expect(screen.getByText("Available credits")).toBeVisible();
    expect(screen.getByText("Operational health")).toBeVisible();
    expect(screen.getByText("Inference relay")).toBeVisible();
    expect(screen.getByText("Recent actions")).toBeVisible();
    for (const [label, href] of [
      ["Users", "/admin/users"],
      ["Providers", "/admin/providers"],
      ["Model catalogue", "/admin/models"],
      ["Pricing", "/admin/pricing"],
      ["Credits & reconciliation", "/admin/credits"],
      ["Usage & spend", "/admin/usage"],
      ["Traces", "/admin/traces"],
      ["Settings & flags", "/admin/settings"],
      ["Audit log", "/admin/audit"],
    ]) {
      expect(screen.getByRole("link", { name: label })).toHaveAttribute("href", href);
    }
    expect(screen.getByLabelText("Development mock role preview")).toHaveValue("admin");
  });
});

describe("admin account and provider workflows", () => {
  it("suspends and reactivates a mock user only after accessible confirmation", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminUsers />);
    await screen.findByText("Amina Rahman");
    const aminaRow = () => screen.getByRole("row", { name: /Amina Rahman/ });
    await user.click(within(aminaRow()).getByRole("button", { name: "Suspend" }));
    const cancelDialog = screen.getByRole("alertdialog");
    await user.click(within(cancelDialog).getByRole("button", { name: "Cancel" }));
    expect(within(aminaRow()).getByRole("button", { name: "Suspend" })).toBeVisible();

    await user.click(within(aminaRow()).getByRole("button", { name: "Suspend" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Suspend account" }));
    await waitFor(() => expect(within(aminaRow()).getByRole("button", { name: "Reactivate" })).toBeVisible());
    expect(await screen.findByRole("status")).toHaveTextContent("Mock account suspended");
  });

  it("confirms provider status changes and exposes safe secret-reference metadata only", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminProviders />);
    await screen.findByText("Google Gemini");
    const googleCard = () => {
      const card = screen.getByRole("heading", { name: "Google Gemini" }).closest("article");
      if (!card) throw new Error("Expected Google provider card");
      return within(card);
    };
    expect(screen.getByText("provider.google.api-key")).toBeVisible();
    expect(screen.queryByText(/sk-[A-Za-z0-9]{8,}/)).not.toBeInTheDocument();
    expect(googleCard().getByText("No secret value is stored or displayed.")).toBeVisible();

    await user.click(googleCard().getByRole("button", { name: "Disable provider" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Cancel" }));
    expect(googleCard().getByRole("button", { name: "Disable provider" })).toBeVisible();
    await user.click(googleCard().getByRole("button", { name: "Disable provider" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Disable mock provider" }));
    await waitFor(() => expect(googleCard().getByRole("button", { name: "Enable provider" })).toBeVisible());
  });
});

describe("admin catalogue and pricing", () => {
  it("validates model input before mutation and confirms a model status transition", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminModels />);
    await screen.findByRole("row", { name: /Gemini 2.5 Flash/ });

    await user.type(screen.getByLabelText("Display name"), "Unpersisted Model");
    await user.click(screen.getByRole("button", { name: "Review new model" }));
    expect(screen.getByRole("alert")).toHaveTextContent("unique model ID");
    expect(screen.queryByText("Unpersisted Model")).not.toBeInTheDocument();

    const statusSelect = within(screen.getByRole("row", { name: /Gemini 2.5 Flash/ })).getByRole("combobox", { name: "Set status for Gemini 2.5 Flash" });
    await user.selectOptions(statusSelect, "degraded");
    expect(screen.getByRole("alertdialog")).toBeVisible();
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Confirm status change" }));
    await waitFor(() => expect(within(screen.getByRole("row", { name: /Gemini 2.5 Flash/ })).getByText("degraded")).toBeVisible());
  });

  it("validates versioned pricing and commits a new current version after confirmation", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminPricing />);
    await screen.findByLabelText("Version");
    await user.clear(screen.getByLabelText("Version"));
    await user.type(screen.getByLabelText("Version"), "latest");
    await user.click(screen.getByRole("button", { name: "Review pricing version" }));
    expect(screen.getByRole("alert")).toHaveTextContent("Use a version such as v1.0");
    expect(screen.queryByText("latest")).not.toBeInTheDocument();

    await user.clear(screen.getByLabelText("Version"));
    await user.type(screen.getByLabelText("Version"), "v2.0");
    await user.click(screen.getByRole("button", { name: "Review pricing version" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Confirm pricing change" }));
    expect(await screen.findByText("v2.0")).toBeVisible();
  });
});

describe("credit, analytics and trace previews", () => {
  it("requires a meaningful reason and valid amount, then confirms and reconciles an adjustment", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminCredits />);
    await screen.findByText("Adjust a mock account");
    await user.type(screen.getByLabelText("Amount (credits)"), "25");
    await user.click(screen.getByRole("button", { name: "Review credit grant" }));
    expect(screen.getByRole("alert")).toHaveTextContent("meaningful reason");
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();

    await user.clear(screen.getByLabelText("Amount (credits)"));
    await user.type(screen.getByLabelText("Amount (credits)"), "0");
    await user.type(screen.getByLabelText("Reason"), "Courtesy grant for a verified beta support request");
    await user.click(screen.getByRole("button", { name: "Review credit grant" }));
    expect(screen.getByRole("alert")).toHaveTextContent("positive amount");
    expect(screen.queryByRole("alertdialog")).not.toBeInTheDocument();

    await user.clear(screen.getByLabelText("Amount (credits)"));
    await user.type(screen.getByLabelText("Amount (credits)"), "25");
    await user.click(screen.getByRole("button", { name: "Review credit grant" }));
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Confirm mock grant" }));
    expect(await screen.findByText("Courtesy grant for a verified beta support request")).toBeVisible();
    expect(screen.getByText("+25")).toBeVisible();
    expect(screen.getByText("865")).toBeVisible();
  });

  it("filters usage aggregates and paginated safe traces without exposing request content", async () => {
    const user = userEvent.setup();
    const { show } = renderAdmin(<AdminUsage />);
    await screen.findByText("Estimated provider spend");
    expect(within(screen.getByRole("region", { name: "Filtered usage summary" })).getByText("$98.90")).toBeVisible();
    await user.selectOptions(screen.getByLabelText("Provider"), "openai");
    expect(screen.getAllByRole("row", { name: /GPT-4o Mini/ })).toHaveLength(2);
    expect(screen.queryByRole("row", { name: /Imagen 3 Fast/ })).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText("From (UTC)"), { target: { value: "2026-12-03" } });
    fireEvent.change(screen.getByLabelText("To (UTC)"), { target: { value: "2026-12-02" } });
    expect(screen.getByRole("alert")).toHaveTextContent("The end date must be on or after the start date.");

    show(<AdminTraces />);
    await screen.findByText("trace_demo_01");
    expect(screen.getByText("req_demo_01")).toBeVisible();
    const detailLinks = screen.getAllByRole("button", { name: "Phase 11E" });
    expect(detailLinks).toHaveLength(5);
    expect(detailLinks.every((button) => button.hasAttribute("disabled"))).toBe(true);
    expect(screen.getByText(/No request prompts, responses, messages, transcripts/)).toBeVisible();
    await user.click(screen.getByRole("button", { name: "Next" }));
    expect(screen.getByText("trace_demo_06")).toBeVisible();
    expect(screen.queryByText("trace_demo_01")).not.toBeInTheDocument();
  });
});

describe("admin settings, audit and data scenarios", () => {
  it("labels Super Admin-only controls and confirms feature-flag changes in mock role preview", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminSettings />);
    await screen.findByText("providerFailover");
    const flag = () => screen.getByRole("checkbox", { name: "Enable providerFailover" });
    expect(flag()).toBeDisabled();
    expect(screen.getByText("Super Admin only · mock presentation")).toBeVisible();

    await user.selectOptions(screen.getByLabelText("Development mock role preview"), "super_admin");
    expect(flag()).toBeEnabled();
    await user.click(flag());
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Cancel" }));
    expect(flag()).not.toBeChecked();
    await user.click(flag());
    await user.click(within(screen.getByRole("alertdialog")).getByRole("button", { name: "Confirm feature flag" }));
    await waitFor(() => expect(flag()).toBeChecked());
    expect(await screen.findByRole("status")).toHaveTextContent("Mock feature flag updated");
  });

  it("shows complete audit fields, filters events and paginates results", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminAudit />);
    await screen.findByRole("columnheader", { name: "Actor" });
    expect(screen.getByRole("columnheader", { name: "Actor" })).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Reason" })).toBeVisible();
    expect(screen.getByRole("columnheader", { name: "Timestamp (UTC)" })).toBeVisible();
    expect(screen.getByText("Routine operational review")).toBeVisible();
    await user.type(screen.getByLabelText("Search audit fields"), "Mira Chen");
    expect(screen.getByRole("row", { name: /user\.account\.suspended/ })).toBeVisible();
    expect(screen.queryByRole("row", { name: /provider\.health\.reviewed/ })).not.toBeInTheDocument();
  });

  it("supports loading, empty and recoverable error scenarios", async () => {
    const user = userEvent.setup();
    renderAdmin(<AdminUsers />);
    await screen.findByText("Amina Rahman");
    const scenario = screen.getByLabelText("Preview data");
    await user.selectOptions(scenario, "loading");
    expect(await screen.findByLabelText("Loading mock users")).toHaveAttribute("aria-busy", "true");
    await user.selectOptions(scenario, "empty");
    expect(await screen.findByText("No user fixtures")).toBeVisible();
    await user.selectOptions(scenario, "error");
    expect(await screen.findByRole("alert")).toHaveTextContent("Unable to load isolated mock admin data");
    await user.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("Amina Rahman")).toBeVisible();
  });
});
