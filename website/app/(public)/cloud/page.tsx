import { Cloud, KeyRound } from "lucide-react";

import { PublicPage, Section } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Cloud and BYOK";
const description = "Android uses your own AI provider key. Dialo Cloud is deprecated and has no planned release.";

export const metadata = publicMetadata("/cloud", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <div className="grid min-w-0 gap-4 sm:grid-cols-2 sm:gap-5">
        <Section title="Bring your own key (BYOK)" icon={KeyRound} card>
          Configure a supported provider in the Android app. Model requests go directly to that provider under your provider account and its terms. BYOK does not require a Dialo Cloud account or Dialo credits.
        </Section>
        <Section title="Dialo Cloud (deprecated)" icon={Cloud} card>
          We removed the managed Cloud option from the Android roadmap because of high response latency. Android supports bring your own key (BYOK).
        </Section>
      </div>
    </PublicPage>
  );
}
