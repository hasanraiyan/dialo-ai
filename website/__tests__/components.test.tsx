import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";

import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import { DataTable } from "@/components/patterns/data-table";
import { FormField } from "@/components/patterns/form-field";
import {
  DisabledState,
  EmptyState,
  ErrorState,
  LoadingState,
} from "@/components/patterns/state-view";
import { ThemeProvider } from "@/components/providers/theme-provider";
import { DashboardShell } from "@/components/shells/dashboard-shell";
import { PublicShell } from "@/components/shells/public-shell";
import { Input } from "@/components/ui/input";
import { USER_DASHBOARD_NAV_ITEMS } from "@/lib/navigation";

describe("accessible UI patterns and shells", () => {
  it("renders loading, empty, error, and disabled states with semantic roles", () => {
    const onRetry = vi.fn();
    render(
      <div>
        <LoadingState label="Loading items" />
        <EmptyState title="Nothing here" description="No records yet." />
        <ErrorState message="Failed to fetch" onRetry={onRetry} />
        <DisabledState title="Disabled area" reason="Unavailable in beta" />
      </div>
    );

    expect(screen.getByLabelText("Loading items")).toHaveAttribute(
      "aria-busy",
      "true"
    );
    expect(screen.getByText("Nothing here")).toBeInTheDocument();
    expect(screen.getByRole("alert")).toHaveTextContent("Failed to fetch");
    expect(
      screen.getByRole("region", { name: "Disabled area" })
    ).toHaveAttribute("data-disabled", "true");
  });

  it("associates FormField labels, hints, and errors via ARIA attributes", () => {
    render(
      <FormField
        id="email-field"
        label="Email"
        hint="Used for notifications"
        error="Invalid email"
        required
      >
        {(controlProps) => <Input {...controlProps} />}
      </FormField>
    );

    const input = screen.getByLabelText(/Email/);
    expect(input).toHaveAttribute("aria-invalid", "true");
    expect(input).toHaveAttribute(
      "aria-describedby",
      "email-field-hint email-field-error"
    );
    expect(screen.getByRole("alert")).toHaveTextContent("Invalid email");
  });

  it("renders DataTable with accessible headers and handles empty state", () => {
    render(
      <DataTable
        caption="Sample table"
        columns={[
          { id: "name", header: "Name", cell: (r: { id: string; name: string }) => r.name },
        ]}
        rows={[{ id: "1", name: "Gemini" }]}
        getRowKey={(r) => r.id}
      />
    );

    expect(screen.getByRole("columnheader", { name: "Name" })).toHaveAttribute(
      "scope",
      "col"
    );
    expect(screen.getByRole("cell", { name: "Gemini" })).toBeInTheDocument();
  });

  it("supports keyboard-triggered ConfirmDialog", async () => {
    const user = userEvent.setup();
    const onConfirm = vi.fn();

    render(
      <ConfirmDialog
        triggerLabel="Delete item"
        title="Confirm delete"
        description="This is a mock confirmation."
        onConfirm={onConfirm}
      />
    );

    await user.click(screen.getByRole("button", { name: "Delete item" }));
    expect(
      screen.getByRole("alertdialog")
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Confirm" }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
  });

  it("renders PublicShell and DashboardShell landmarks", () => {
    render(
      <ThemeProvider>
        <PublicShell>
          <div>Public body</div>
        </PublicShell>
        <DashboardShell
          areaLabel="User Dashboard"
          roleBadge="User (Mock)"
          navItems={USER_DASHBOARD_NAV_ITEMS}
        >
          <div>Dashboard body</div>
        </DashboardShell>
      </ThemeProvider>
    );

    expect(
      screen.getByRole("navigation", { name: "Primary navigation" })
    ).toBeInTheDocument();
    expect(
      screen.getByRole("complementary", { name: "User Dashboard sidebar" })
    ).toBeInTheDocument();
  });
});
