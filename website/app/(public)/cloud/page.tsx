import { PublicPage, Section, TextLink } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Cloud and BYOK";
const description = "Compare planned Dialo Cloud access with using your own AI provider key on Android.";

export const metadata = publicMetadata("/cloud", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <div className="grid gap-6 md:grid-cols-2">
      <Section title="Bring your own key (BYOK)">Configure a supported provider in the Android app. Model requests go directly to that provider under your provider account and its terms. BYOK does not require a Dialo Cloud account or Dialo credits.</Section>
      <Section title="Dialo Cloud (planned beta)">Sign in to use eligible models through Dialo’s managed service. The planned beta uses usage credits and quotas. Model availability, credit allocations, and access dates are pending. Paid plans and top-ups are outside the beta scope.</Section>
      </div>
      <Section title="What stays on Android">Dialo runs the assistant and authorized device actions on your phone in either mode. Cloud is planned to route model requests. Cloud conversation history and sharing prompt or response content in diagnostic traces are separate opt-ins. The plan also includes sanitized operational trace metadata by default.</Section>
      <div className="flex flex-wrap gap-4">
        <TextLink href="/dashboard">Open Cloud dashboard</TextLink>
        <TextLink href="/download">Check beta availability</TextLink>
      </div>
    </PublicPage>
  );
}
