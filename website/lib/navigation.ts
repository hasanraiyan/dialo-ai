export interface NavItem {
  href: string;
  label: string;
  description?: string;
  group?: string;
}

export const PUBLIC_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/", label: "Overview" },
  { href: "/features", label: "Features" },
  { href: "/cloud", label: "Cloud and BYOK" },
  { href: "/docs", label: "Docs" },
  { href: "/download", label: "Beta access" },
];

export const PUBLIC_FOOTER_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/privacy", label: "Privacy" },
  { href: "/terms", label: "Terms" },
  { href: "/support", label: "Support" },
];

export const USER_DASHBOARD_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/dashboard", label: "Overview", group: "Workspace" },
  { href: "/dashboard/credits", label: "Credits", group: "Workspace" },
  { href: "/dashboard/models", label: "AI Models", group: "Workspace" },
  { href: "/dashboard/usage", label: "Usage", group: "Activity" },
  { href: "/dashboard/transactions", label: "Transactions", group: "Activity" },
  { href: "/dashboard/conversations", label: "Conversations", group: "Activity" },
  { href: "/dashboard/traces", label: "Traces", group: "Activity" },
  { href: "/dashboard/profile", label: "Profile", group: "Account" },
  { href: "/dashboard/sessions", label: "Sessions", group: "Account" },
  { href: "/dashboard/preferences", label: "Preferences", group: "Account" },
  { href: "/dashboard/account", label: "Account", group: "Account" },
  { href: "/dashboard/sign-in", label: "Sign-in preview", group: "Account" },
];

export const ADMIN_DASHBOARD_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/admin", label: "Operations overview", group: "Workspace" },
  { href: "/admin/users", label: "Users", group: "Workspace" },
  { href: "/admin/providers", label: "Providers", group: "Workspace" },
  { href: "/admin/models", label: "Model catalogue", group: "Catalogue" },
  { href: "/admin/pricing", label: "Pricing", group: "Catalogue" },
  { href: "/admin/credits", label: "Credits & reconciliation", group: "Operations" },
  { href: "/admin/usage", label: "Usage & spend", group: "Operations" },
  { href: "/admin/traces", label: "Traces", group: "Operations" },
  { href: "/admin/settings", label: "Settings & flags", group: "Administration" },
  { href: "/admin/audit", label: "Audit log", group: "Administration" },
  { href: "/dashboard", label: "User Dashboard" },
];
