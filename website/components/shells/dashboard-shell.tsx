"use client";

import * as React from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { Menu } from "lucide-react";

import { ThemeToggle } from "@/components/theme-toggle";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  Sheet,
  SheetContent,
  SheetHeader,
  SheetTitle,
  SheetTrigger,
} from "@/components/ui/sheet";
import type { NavItem } from "@/lib/navigation";
import { cn } from "@/lib/utils";

export interface DashboardShellProps {
  areaLabel: string;
  roleBadge: "User (Mock)" | "Admin (Mock)";
  navItems: ReadonlyArray<NavItem>;
  children: React.ReactNode;
}

function SidebarNav({
  navItems,
  pathname,
  onNavigate,
}: {
  navItems: ReadonlyArray<NavItem>;
  pathname: string;
  onNavigate?: () => void;
}) {
  return (
    <nav aria-label="Dashboard navigation" className="flex flex-col gap-1">
      {navItems.map((item) => {
        const baseHref = item.href.split("#")[0];
        const active = pathname === item.href || (item.href === baseHref && pathname === baseHref);
        return (
          <Link
            key={item.href}
            href={item.href}
            aria-current={active ? "page" : undefined}
            onClick={onNavigate}
            className={cn(
              "rounded-md px-3 py-2 text-sm font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring",
              active
                ? "bg-sidebar-accent text-sidebar-accent-foreground"
                : "text-muted-foreground hover:bg-sidebar-accent/60 hover:text-sidebar-foreground"
            )}
          >
            {item.label}
          </Link>
        );
      })}
    </nav>
  );
}

export function DashboardShell({
  areaLabel,
  roleBadge,
  navItems,
  children,
}: DashboardShellProps) {
  const pathname = usePathname();
  const [mobileOpen, setMobileOpen] = React.useState(false);

  return (
    <div className="flex min-h-screen bg-background text-foreground">
      <a
        href="#dashboard-main"
        className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-50 focus:rounded-md focus:bg-primary focus:px-3 focus:py-2 focus:text-sm focus:font-medium focus:text-primary-foreground"
      >
        Skip to main content
      </a>

      <aside
        aria-label={`${areaLabel} sidebar`}
        className="hidden w-64 shrink-0 border-r border-sidebar-border bg-sidebar p-4 md:flex md:flex-col md:justify-between"
      >
        <div className="space-y-6">
          <div className="flex items-center justify-between gap-2 px-1">
            <Link
              href="/"
              className="flex items-center gap-2 font-semibold tracking-tight text-sidebar-foreground"
            >
              <span className="inline-flex size-7 items-center justify-center rounded-lg bg-sidebar-primary text-xs font-bold text-sidebar-primary-foreground">
                D
              </span>
              <span>Dialo Cloud</span>
            </Link>
            <Badge variant="outline">{roleBadge}</Badge>
          </div>
          <SidebarNav navItems={navItems} pathname={pathname} />
        </div>
        <p className="px-2 text-xs text-muted-foreground">
          Development mock shell. Not a production authorization boundary.
        </p>
      </aside>

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-30 flex h-16 items-center justify-between gap-3 border-b border-border bg-background/95 px-4 backdrop-blur-sm sm:px-6">
          <div className="flex items-center gap-3">
            <div className="md:hidden">
              <Sheet open={mobileOpen} onOpenChange={setMobileOpen}>
                <SheetTrigger
                  render={
                    <Button
                      type="button"
                      variant="outline"
                      size="icon"
                      aria-label={`Open ${areaLabel} navigation`}
                    >
                      <Menu className="size-4" aria-hidden="true" />
                    </Button>
                  }
                />
                <SheetContent side="left" className="w-72">
                  <SheetHeader>
                    <SheetTitle>{areaLabel}</SheetTitle>
                  </SheetHeader>
                  <div className="mt-6">
                    <SidebarNav
                      navItems={navItems}
                      pathname={pathname}
                      onNavigate={() => setMobileOpen(false)}
                    />
                  </div>
                </SheetContent>
              </Sheet>
            </div>
            <h1 className="text-base font-semibold tracking-tight sm:text-lg">
              {areaLabel}
            </h1>
            <Badge variant="secondary" className="hidden sm:inline-flex">
              {roleBadge}
            </Badge>
          </div>
          <ThemeToggle />
        </header>

        <main
          id="dashboard-main"
          className="flex-1 p-4 sm:p-6 lg:p-8"
        >
          <div className="mx-auto max-w-6xl space-y-6">{children}</div>
        </main>
      </div>
    </div>
  );
}
