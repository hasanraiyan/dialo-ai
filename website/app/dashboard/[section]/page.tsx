import { notFound } from "next/navigation";
import type { ComponentType } from "react";

import {
  ModelsView,
  UsageView,
  TransactionsView,
} from "@/components/dashboard/activity-views";
import {
  AccountView,
  PreferencesView,
  ProfileView,
  SessionsView,
  SignInView,
  TracesView,
} from "@/components/dashboard/dashboard-account";
import { CreditsView } from "@/components/dashboard/dashboard-overview";
import { ConversationsView } from "@/components/dashboard/history-views";

import { requireDashboardPreview } from "../_preview";

const sections = {
  credits: CreditsView,
  models: ModelsView,
  usage: UsageView,
  transactions: TransactionsView,
  conversations: ConversationsView,
  sessions: SessionsView,
  profile: ProfileView,
  preferences: PreferencesView,
  account: AccountView,
  traces: TracesView,
  "sign-in": SignInView,
} satisfies Record<string, ComponentType>;

function isDashboardSection(section: string): section is keyof typeof sections {
  return Object.hasOwn(sections, section);
}

export default async function DashboardSectionPage({ params }: { params: Promise<{ section: string }> }) {
  await requireDashboardPreview();
  const { section } = await params;
  if (!isDashboardSection(section)) notFound();
  const View = sections[section];
  return <View />;
}
