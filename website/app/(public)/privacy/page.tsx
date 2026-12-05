import { PublicPage, Section, TextLink, DraftNotice } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Privacy policy draft";
const description = "Review Dialo’s draft privacy disclosures for Android, BYOK, and the deprecated Cloud preview.";

export const metadata = publicMetadata("/privacy", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <DraftNotice />
      <Section title="Android and BYOK">Dialo stores personal memory and files on the device. BYOK sends model requests and included context to your selected provider, which handles them under its own privacy policy.</Section>
      <Section title="Cloud preview data handling">The Cloud preview was designed to process account information, model requests, usage and credit records, and sanitized operational trace metadata. Saving Cloud conversation history and sharing prompt or response content in traces each require a separate opt-in. SIM call recordings and transcripts are excluded from Cloud history and tracing.</Section>
      <Section title="Retention and requests">Provider disclosures, retention periods, deletion and backup timelines, and the privacy contact are pending owner review. <TextLink href="/support">See current support options</TextLink>.</Section>
    </PublicPage>
  );
}
