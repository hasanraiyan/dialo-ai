import { PublicPage, Section, DraftNotice } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Terms draft";
const description = "Review the draft terms for Dialo Android, SIM calling, and BYOK.";

export const metadata = publicMetadata("/terms", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <DraftNotice />
      <Section title="Android and external services">SIM calls use your carrier and may incur carrier charges. If you connect a provider through BYOK, its terms and charges apply to requests you send. Review AI output before acting on it.</Section>
      <Section title="Open items for owner review">The service operator, eligibility, governing law, and final contact details require confirmation before publication.</Section>
    </PublicPage>
  );
}
