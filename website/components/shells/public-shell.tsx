"use client";

import * as React from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { ArrowRight, Menu } from "lucide-react";

import { ThemeToggle } from "@/components/theme-toggle";
import { Button, buttonVariants } from "@/components/ui/button";
import {
  Sheet,
  SheetContent,
  SheetHeader,
  SheetTitle,
  SheetTrigger,
} from "@/components/ui/sheet";
import { PUBLIC_FOOTER_ITEMS, PUBLIC_NAV_ITEMS } from "@/lib/navigation";
import { LiveApi, type Profile } from "@/lib/live-api";
import { cn } from "@/lib/utils";

export interface PublicShellProps {
  children: React.ReactNode;
}

const sessionOrigin = process.env.NEXT_PUBLIC_DATA_MODE === "api"
  ? process.env.NEXT_PUBLIC_API_BASE_URL
  : undefined;

function AccountLink() {
  const [signedIn, setSignedIn] = React.useState<boolean | null>(sessionOrigin ? null : false);

  React.useEffect(() => {
    if (!sessionOrigin) return;
    const origin = sessionOrigin;
    let pending: AbortController | undefined;
    const checkSession = () => {
      pending?.abort();
      const controller = new AbortController();
      pending = controller;
      const api = new LiveApi(origin, () => {});
      void api.request<Profile>("/me", { signal: controller.signal }).then(
        () => { if (!controller.signal.aborted) setSignedIn(true); },
        () => { if (!controller.signal.aborted) setSignedIn(false); },
      );
    };

    const channel = typeof BroadcastChannel === "undefined"
      ? undefined
      : new BroadcastChannel("dialo-session:" + origin);
    channel?.addEventListener("message", (event) => {
      if (event.data === "session-changed") checkSession();
    });
    const checkRestoredPage = (event: PageTransitionEvent) => {
      if (event.persisted) checkSession();
    };
    window.addEventListener("pageshow", checkRestoredPage);
    checkSession();
    return () => {
      pending?.abort();
      channel?.close();
      window.removeEventListener("pageshow", checkRestoredPage);
    };
  }, []);

  if (signedIn === null) return <span aria-hidden="true" className="h-11 w-20" />;
  return (
    <Link href="/dashboard" className={cn(buttonVariants(), "min-h-11 px-4")}>
      {signedIn ? "Dashboard" : "Log in"}
    </Link>
  );
}

function BrandLink({ label = "Dialo" }: { label?: string }) {
  return (
    <Link href="/" className="inline-flex min-h-11 w-fit items-center gap-2.5 rounded-md font-semibold tracking-tight text-foreground">
      <span aria-hidden="true" className="grid size-8 place-items-center rounded-md bg-primary text-sm font-bold text-primary-foreground">
        D
      </span>
      <span className="text-lg">{label}</span>
    </Link>
  );
}

function PublicNavigation({ pathname, onNavigate }: { pathname: string; onNavigate?: () => void }) {
  return (
    <nav
      aria-label={onNavigate ? "Mobile navigation" : "Primary navigation"}
      className={onNavigate ? "flex flex-col gap-1" : "hidden items-center gap-1 lg:flex"}
    >
      {PUBLIC_NAV_ITEMS.map(({ href, label }) => {
        const active = pathname === href;
        const isBeta = href === "/download";
        return (
          <Link
            key={href}
            href={href}
            aria-current={active ? "page" : undefined}
            onNavigate={onNavigate}
            className={cn(
              isBeta
                ? cn(buttonVariants(), "min-h-11 gap-2 px-3 text-sm", onNavigate ? "mt-3 justify-between" : "ml-2")
                : "flex min-h-11 items-center rounded-md px-3 text-sm font-medium transition-colors motion-reduce:transition-none",
              !isBeta && (active ? "bg-brand-subtle text-brand-ink" : "text-muted-foreground hover:bg-muted hover:text-foreground"),
            )}
          >
            {label}
            {isBeta && <ArrowRight aria-hidden="true" className="size-4" />}
          </Link>
        );
      })}
    </nav>
  );
}

export function PublicShell({ children }: PublicShellProps) {
  const pathname = usePathname() ?? "";
  const [mobileOpen, setMobileOpen] = React.useState(false);

  return (
    <div className="flex min-h-screen flex-col bg-background text-foreground">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-50 focus:rounded-md focus:bg-primary focus:px-3 focus:py-2 focus:text-sm focus:font-medium focus:text-primary-foreground"
      >
        Skip to content
      </a>

      <header className="sticky top-0 z-40 border-b border-border bg-background">
        <div className="dialo-container flex h-(--header-height) items-center justify-between gap-2 sm:gap-4">
          <BrandLink />
          <PublicNavigation pathname={pathname} />
          <div className="flex shrink-0 items-center gap-2">
            <ThemeToggle />
            <div className="lg:hidden">
              <Sheet open={mobileOpen} onOpenChange={setMobileOpen}>
                <SheetTrigger
                  render={
                    <Button
                      type="button"
                      variant="outline"
                      size="icon"
                      className="size-11"
                      aria-label="Open navigation menu"
                    >
                      <Menu className="size-4" aria-hidden="true" />
                    </Button>
                  }
                />
                <SheetContent side="right" className="overflow-y-auto data-[side=right]:w-[min(20rem,calc(100vw-1.5rem))]">
                  <SheetHeader className="border-b border-border px-5 py-4">
                    <SheetTitle className="flex min-h-9 items-center pr-9 text-base font-semibold">Dialo navigation</SheetTitle>
                  </SheetHeader>
                  <div className="p-4">
                    <PublicNavigation pathname={pathname} onNavigate={() => setMobileOpen(false)} />
                  </div>
                </SheetContent>
              </Sheet>
            </div>
            <AccountLink />
          </div>
        </div>
      </header>

      <main id="main-content" tabIndex={-1} className="flex-1 scroll-mt-(--header-height)">
        {children}
      </main>

      <footer className="border-t border-border bg-muted/35 py-6 sm:py-8">
        <div className="dialo-container flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
          <BrandLink label="Dialo for Android" />
          <nav aria-label="Footer navigation" className="flex flex-wrap gap-x-5 gap-y-1">
            {PUBLIC_FOOTER_ITEMS.map(({ href, label }) => (
              <Link key={href} href={href} aria-current={pathname === href ? "page" : undefined} className="inline-flex min-h-11 items-center rounded-sm text-sm font-medium text-muted-foreground underline-offset-4 hover:text-foreground hover:underline aria-[current=page]:text-brand-ink">
                {label}
              </Link>
            ))}
          </nav>
        </div>
      </footer>
    </div>
  );
}
