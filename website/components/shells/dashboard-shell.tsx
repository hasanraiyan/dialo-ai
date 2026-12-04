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
  SheetDescription,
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
    <nav aria-label="Dashboard navigation" className="flex flex-col gap-0.5">
      {navItems.map((item, index) => {
        const baseHref = item.href.split("#")[0];
        const active = pathname === item.href || (
          item.href.startsWith("/dashboard/") && pathname.startsWith(`${item.href}/`)
        );
        const Icon = DASHBOARD_ICONS[baseHref];
        return (
          <React.Fragment key={item.href}>
            {item.group && item.group !== navItems[index - 1]?.group && (
              <p className="px-3 pt-4 pb-1 text-xs font-medium text-muted-foreground first:pt-0">
                {item.group}
              </p>
            )}
            <Link
              href={item.href}
              aria-current={active ? "page" : undefined}
              onClick={onNavigate}
              className={cn(
                "flex min-h-11 items-center gap-2.5 rounded-md px-3 py-2 text-sm font-medium transition-colors lg:min-h-9",
                active
                  ? "bg-sidebar-accent text-sidebar-accent-foreground [&>svg]:text-sidebar-primary"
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
  const isPreview = roleBadge.endsWith("(Mock)");
  const roleLabel = roleBadge === "User (Mock)" ? "Mock preview" : roleBadge;

  return (
    <div className="flex min-h-dvh bg-background text-foreground">
      <a
        href="#dashboard-main"
        className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-50 focus:rounded-md focus:bg-primary focus:px-3 focus:py-2 focus:text-sm focus:font-medium focus:text-primary-foreground"
      >
        Skip to main content
      </a>

      <aside
        aria-label={`${areaLabel} sidebar`}
        className="sticky top-0 hidden h-dvh w-56 shrink-0 flex-col overflow-y-auto border-r border-sidebar-border bg-sidebar p-4 lg:flex xl:w-60"
      >
        <Link href="/" className="mb-5 flex min-h-10 w-fit items-center gap-2.5 rounded-md px-1 font-semibold tracking-tight text-sidebar-foreground">
          <span aria-hidden="true" className="inline-flex size-8 items-center justify-center rounded-md bg-primary text-sm font-bold text-primary-foreground">D</span>
          <span>Dialo Cloud</span>
        </Link>
        <SidebarNav navItems={navItems} pathname={pathname} />
        {isPreview && <p className="mt-5 border-t border-sidebar-border px-2 pt-4 text-xs text-muted-foreground">
          Preview changes reset on reload.
        </p>}
      </aside>

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-30 border-b border-border bg-background px-4 sm:px-6 lg:px-8 xl:px-10">
          <div className="mx-auto flex min-h-16 max-w-6xl items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-2 sm:gap-3">
            <div className="shrink-0 lg:hidden">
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
                <SheetContent side="left" className="data-[side=left]:w-80 max-w-[calc(100vw-1.5rem)] overflow-y-auto">
                  <SheetHeader>
                    <SheetTitle>{areaLabel}</SheetTitle>
                    <SheetDescription className="sr-only">Navigate between workspace pages.</SheetDescription>
                    <Badge variant="outline" className="mt-2 w-fit">{roleLabel}</Badge>
                  </SheetHeader>
                  <div className="px-3 pb-5">
                    <SidebarNav
                      navItems={navItems}
                      pathname={pathname}
                      onNavigate={() => setMobileOpen(false)}
                    />
                  </div>
                </SheetContent>
              </Sheet>
            </div>
            <span className="text-sm leading-tight font-semibold tracking-tight sm:text-base">
              {areaLabel}
            </span>
            <Badge variant="outline" className="hidden sm:inline-flex">
              {roleLabel}
            </Badge>
            </div>
            <ThemeToggle className="shrink-0" />
          </div>
        </header>

        <main
          id="dashboard-main"
          tabIndex={-1}
          className="min-w-0 flex-1 scroll-mt-16 bg-muted/20 px-4 py-6 sm:px-6 sm:py-8 lg:px-8 xl:px-10"
        >
          <div className="mx-auto max-w-6xl space-y-6">{children}</div>
        </main>
      </div>
    </div>
  );
}
