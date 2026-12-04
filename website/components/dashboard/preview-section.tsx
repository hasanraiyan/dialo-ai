import { ModelsView, UsageView, TransactionsView } from "./activity-views";
import { AccountView, PreferencesView, ProfileView, SessionsView, SignInView, TracesView } from "./dashboard-account";
import { CreditsView } from "./dashboard-overview";
import { ConversationsView } from "./history-views";

const views = {
  credits: CreditsView, models: ModelsView, usage: UsageView, transactions: TransactionsView,
  conversations: ConversationsView, sessions: SessionsView, profile: ProfileView, preferences: PreferencesView,
  account: AccountView, traces: TracesView, "sign-in": SignInView,
};

export function PreviewSection({ section }: { section: string }) {
  const View = views[section as keyof typeof views];
  return View ? <View /> : null;
}
