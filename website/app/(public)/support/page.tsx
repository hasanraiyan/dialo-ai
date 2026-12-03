import { PublicPage, Section, TextLink, REPOSITORY_URL } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Support";
const description = "Find Dialo setup help and report public Android or website issues.";

export const metadata = publicMetadata("/support", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <Section title="Setup and availability">Read the <TextLink href="/docs">Android setup guide</TextLink> or <TextLink href="/download">check download and beta access status</TextLink>.</Section>
      <Section title="Report a public issue">Use the <TextLink href={REPOSITORY_URL + "/issues"}>GitHub issue tracker</TextLink> for public bug reports. Include your Android version, device model, and what you expected to happen. Omit API keys, phone numbers, call recordings, and private logs.</Section>
      <Section title="Private support">A private account or privacy support channel is pending beta launch.</Section>
    </PublicPage>
  );
}
