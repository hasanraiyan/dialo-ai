import { render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

const request = vi.hoisted(() => vi.fn());

vi.mock("next/navigation", () => ({ usePathname: () => "/" }));
vi.mock("@/components/theme-toggle", () => ({ ThemeToggle: () => null }));
vi.mock("@/lib/live-api", () => ({
  LiveApi: class {
    request = request;
  },
}));

afterEach(() => {
  vi.unstubAllEnvs();
  vi.resetModules();
  request.mockReset();
});

describe("public header account link", () => {
  it.each([
    { signedIn: true, label: "Dashboard", otherLabel: "Log in" },
    { signedIn: false, label: "Log in", otherLabel: "Dashboard" },
  ])("shows $label after checking the browser session", async ({ signedIn, label, otherLabel }) => {
    vi.stubEnv("NEXT_PUBLIC_DATA_MODE", "api");
    vi.stubEnv("NEXT_PUBLIC_API_BASE_URL", "https://api.dialo.test");
    if (signedIn) request.mockResolvedValue({ id: "test-user" });
    else request.mockRejectedValue(new Error("Session unavailable"));

    const { PublicShell } = await import("@/components/shells/public-shell");
    render(<PublicShell>Dialo</PublicShell>);

    expect(await screen.findByRole("link", { name: label, exact: true })).toHaveAttribute("href", "/dashboard");
    expect(screen.queryByRole("link", { name: otherLabel, exact: true })).not.toBeInTheDocument();
    expect(request).toHaveBeenCalledWith("/me", { signal: expect.any(AbortSignal) });
  });
});
