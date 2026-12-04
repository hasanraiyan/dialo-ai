"use client";

import * as React from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import {
  Activity, ArrowDownUp, AudioLines, Banknote, Box, CircleUserRound, CreditCard,
  FileClock, Flag, LayoutGrid, LogIn, Menu, MessagesSquare, Monitor, Network,
  Settings2, Shield, Users,
  type LucideIcon,
} from "lucide-react";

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
  roleBadge: "User (Mock)" | "Admin (Mock)" | "Super Admin (Mock)" | "User" | "Admin" | "Super Admin";
  navItems: ReadonlyArray<NavItem>;
  children: React.ReactNode;
}

const DASHBOARD_ICONS: Record<string, LucideIcon> = {
  "/dashboard": LayoutGrid,
  "/dashboard/credits": CreditCard,
  "/dashboard/models": Box,
  "/dashboard/usage": Activity,
  "/dashboard/transactions": ArrowDownUp,
  "/dashboard/conversations": MessagesSquare,
  "/dashboard/traces": AudioLines,
  "/dashboard/profile": CircleUserRound,
  "/dashboard/sessions": Monitor,
  "/dashboard/preferences": Settings2,
  "/dashboard/account": Shield,
  "/dashboard/sign-in": LogIn,
  "/admin": LayoutGrid,
  "/admin/users": Users,
  "/admin/providers": Network,
  "/admin/models": Box,
  "/admin/pricing": Banknote,
  "/admin/credits": CreditCard,
  "/admin/usage": Activity,
  "/admin/traces": AudioLines,
  "/admin/settings": Flag,
  "/admin/audit": FileClock,
};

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
      {navItems.map((item, index) => {
        const baseHref = item.href.split("#")[0];
        const active = pathname === item.href || (
          item.href.startsWith("/dashboard/") && pathname.startsWith(`${item.href}/`)
        );
        const Icon = DASHBOARD_ICONS[baseHref];
        return (
          <React.Fragment key={item.href}>
            {item.group && item.group !== navItems[index - 1]?.group && (
              <p className="px-3 pt-3 pb-1 text-xs font-medium text-muted-foreground first:pt-0">
                {item.group}
              </p>
            )}
            <Link
              href={item.href}
              aria-current={active ? "page" : undefined}
              onClick={onNavigate}
              className={cn(
                "flex min-h-8 items-center gap-2.5 rounded-md px-3 py-1.5 text-sm font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring",
                active
                  ? "bg-primary/10 text-primary dark:bg-primary/25 dark:text-blue-200"
                  : "text-muted-foreground hover:bg-sidebar-accent/60 hover:text-sidebar-foreground"
              )}
            >
              {Icon && <Icon className="size-4 shrink-0" aria-hidden="true" />}
              {item.label}
            </Link>
          </React.Fragment>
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
  const pathname = usePathname() ?? "";
  const [mobileOpen, setMobileOpen] = React.useState(false);
  const isUserDashboard = pathname.startsWith("/dashboard");
  const AreaLabel = isUserDashboard ? "span" : "h1";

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
        className="hidden w-55 shrink-0 border-r border-sidebar-border bg-sidebar p-4 md:sticky md:top-0 md:flex md:h-dvh md:flex-col md:justify-between md:overflow-y-auto lg:w-60"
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
            {!isUserDashboard && <Badge variant="outline">{roleBadge}</Badge>}
          </div>
          <SidebarNav navItems={navItems} pathname={pathname} />
        </div>
        <p className="mt-5 border-t border-sidebar-border px-2 pt-4 text-xs text-muted-foreground">
          {isUserDashboard ? "Preview changes reset on reload." : "Development mock shell. Not a production authorization boundary."}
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
                <SheetContent side="left" className="w-72 max-w-[90vw] overflow-y-auto">
                  <SheetHeader>
                    <SheetTitle>{areaLabel}</SheetTitle>
                  </SheetHeader>
                  <div className="mt-2 px-3 pb-5">
                    <SidebarNav
                      navItems={navItems}
                      pathname={pathname}
                      onNavigate={() => setMobileOpen(false)}
                    />
                  </div>
                </SheetContent>
              </Sheet>
            </div>
            <AreaLabel className="text-base font-semibold tracking-tight sm:text-lg">
              {areaLabel}
            </AreaLabel>
            <Badge variant="secondary" className="hidden sm:inline-flex">
              {roleBadge === "User (Mock)" ? "Mock preview" : roleBadge}
            </Badge>
          </div>
          <ThemeToggle />
        </header>

        <main
          id="dashboard-main"
          tabIndex={-1}
          className="min-w-0 flex-1 scroll-mt-16 p-4 sm:p-6 lg:p-8"
        >
          <div className="mx-auto max-w-6xl space-y-6">{children}</div>
        </main>
      </div>
    </div>
  );
}
