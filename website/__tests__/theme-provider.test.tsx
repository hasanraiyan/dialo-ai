import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";

import {
  THEME_STORAGE_KEY,
  ThemeProvider,
  useTheme,
} from "@/components/providers/theme-provider";
import { ThemeToggle } from "@/components/theme-toggle";

function mockMatchMedia(prefersDark: boolean) {
  const listeners = new Set<() => void>();
  Object.defineProperty(window, "matchMedia", {
    writable: true,
    value: vi.fn().mockImplementation((query: string) => ({
      matches: prefersDark,
      media: query,
      addEventListener: (_event: string, cb: () => void) => listeners.add(cb),
      removeEventListener: (_event: string, cb: () => void) => listeners.delete(cb),
    })),
  });
  return listeners;
}

function ThemeDebug() {
  const { theme, resolvedTheme } = useTheme();
  return (
    <div data-testid="theme-state">
      {theme}:{resolvedTheme}
    </div>
  );
}

describe("ThemeProvider and ThemeToggle", () => {
  beforeEach(() => {
    window.localStorage.clear();
    document.documentElement.classList.remove("dark");
  });

  it("resolves system mode from matchMedia and persists manual selection", async () => {
    mockMatchMedia(true);
    const user = userEvent.setup();

    render(
      <ThemeProvider>
        <ThemeToggle />
        <ThemeDebug />
      </ThemeProvider>
    );

    expect(screen.getByTestId("theme-state")).toHaveTextContent("system:dark");
    expect(document.documentElement.classList.contains("dark")).toBe(true);

    await user.click(screen.getByRole("radio", { name: "Light theme" }));

    expect(screen.getByTestId("theme-state")).toHaveTextContent("light:light");
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe("light");
    expect(document.documentElement.classList.contains("dark")).toBe(false);
  });
});
