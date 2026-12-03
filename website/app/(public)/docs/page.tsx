import { PublicPage, Section, TextLink, REPOSITORY_URL } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Documentation";
const description = "Learn how to set up Dialo on Android, configure BYOK, and check Cloud availability.";

export const metadata = publicMetadata("/docs", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <Section title="Set up Android roles">After installing a verified build, use Android’s default app settings to select Dialo as your Phone app or assistant. You can choose either role independently where your device supports it.</Section>
      <Section title="Connect your AI provider">For BYOK, configure a supported provider and API key in Dialo’s Android settings. Check your provider’s model access and usage terms before sending requests. Keep API keys out of logs and public support reports.</Section>
      <Section title="Cloud setup">Cloud sign-in and setup instructions are pending beta access. <TextLink href="/cloud">Compare Cloud and BYOK</TextLink> or <TextLink href={REPOSITORY_URL}>read the Android source and build guide</TextLink>.</Section>
    </PublicPage>
  );
}
