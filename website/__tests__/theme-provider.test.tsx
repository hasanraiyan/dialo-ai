import { act, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { hydrateRoot } from "react-dom/client";
import { renderToString } from "react-dom/server";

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

  it("moves between themes with arrow keys from the selected option", async () => {
    mockMatchMedia(false);
    const user = userEvent.setup();

    render(<ThemeProvider defaultTheme="light"><ThemeToggle /></ThemeProvider>);

    await user.tab();
    expect(screen.getByRole("radio", { name: "Light theme" })).toHaveFocus();
    await user.keyboard("{ArrowRight}");
    const dark = screen.getByRole("radio", { name: "Dark theme" });
    expect(dark).toHaveFocus();
    expect(dark).toHaveAttribute("aria-checked", "true");
    expect(document.documentElement).toHaveClass("dark");
  });

  it("hydrates with the server default before restoring the saved preference", async () => {
    mockMatchMedia(false);
    window.localStorage.setItem(THEME_STORAGE_KEY, "dark");
    const tree = (
      <ThemeProvider>
        <ThemeToggle />
        <ThemeDebug />
      </ThemeProvider>
    );
    const container = document.createElement("div");
    const errors = vi.spyOn(console, "error").mockImplementation(() => {});

    vi.stubGlobal("window", undefined);
    const serverMarkup = renderToString(tree);
    vi.unstubAllGlobals();
    container.innerHTML = serverMarkup;
    document.body.append(container);

    let root: ReturnType<typeof hydrateRoot> | undefined;
    await act(async () => {
      root = hydrateRoot(container, tree);
    });

    expect(screen.getByTestId("theme-state")).toHaveTextContent("dark:dark");
    expect(container.querySelector('[aria-label="Dark theme"]')).toHaveAttribute(
      "aria-checked",
      "true"
    );
    expect(errors).not.toHaveBeenCalled();

    await act(async () => {
      root?.unmount();
    });
    container.remove();
    errors.mockRestore();
  });
});
