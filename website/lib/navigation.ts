export interface NavItem {
  href: string;
  label: string;
  description?: string;
}

export const PUBLIC_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/", label: "Overview" },
  { href: "/dashboard", label: "User Dashboard" },
  { href: "/admin", label: "Admin Console" },
];

export const USER_DASHBOARD_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/dashboard", label: "Account Overview" },
  { href: "/dashboard#credits", label: "Credits & Quotas" },
  { href: "/dashboard#history", label: "Cloud History" },
  { href: "/", label: "Back to Public Site" },
];

export const ADMIN_DASHBOARD_NAV_ITEMS: ReadonlyArray<NavItem> = [
  { href: "/admin", label: "Operations Overview" },
  { href: "/admin#catalogue", label: "Model Catalogue" },
  { href: "/admin#health", label: "System Health" },
  { href: "/dashboard", label: "User Dashboard" },
];
