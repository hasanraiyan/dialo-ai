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
  { href: "/dashboard/developers", label: "Developer console", group: "Workspace" },
  { href: "/dashboard/devices", label: "Android devices", group: "Telephony" },
  { href: "/dashboard/clients", label: "AI clients", group: "Telephony" },
  { href: "/dashboard/sessions", label: "Sessions", group: "Account" },
  { href: "/dashboard/profile", label: "Profile", group: "Account" },
  { href: "/dashboard/account", label: "Account", group: "Account" },
];

export const ADMIN_DASHBOARD_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/admin", label: "Operations overview", group: "Workspace" },
  { href: "/admin/users", label: "Users", group: "Workspace" },
  { href: "/admin/settings", label: "Settings & flags", group: "Administration" },
  { href: "/admin/audit", label: "Audit log", group: "Administration" },
  { href: "/dashboard", label: "User Dashboard" },
];
