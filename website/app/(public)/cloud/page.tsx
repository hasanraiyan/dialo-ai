import { ArrowRight, Cloud, KeyRound, Smartphone } from "lucide-react";
import Link from "next/link";

import { PublicPage, Section } from "@/components/public-page";
import { buttonVariants } from "@/components/ui/button";
import { publicMetadata } from "@/lib/public-metadata";
import { cn } from "@/lib/utils";

const title = "Cloud and BYOK";
const description = "Compare planned Dialo Cloud access with using your own AI provider key on Android.";

export const metadata = publicMetadata("/cloud", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <div className="grid min-w-0 gap-4 sm:grid-cols-2 sm:gap-5">
        <Section title="Bring your own key (BYOK)" icon={KeyRound} card>
          Configure a supported provider in the Android app. Model requests go directly to that provider under your provider account and its terms. BYOK does not require a Dialo Cloud account or Dialo credits.
        </Section>
        <Section title="Dialo Cloud (planned beta)" icon={Cloud} card>
          Sign in to use eligible models through Dialo’s managed service. The planned beta uses usage credits and quotas. Model availability, credit allocations, and access dates are pending. Paid plans and top-ups are outside the beta scope.
        </Section>
      </div>
      <Section title="What stays on Android" icon={Smartphone}>Dialo runs the assistant and authorized device actions on your phone in either mode. Cloud is planned to route model requests. Cloud conversation history and sharing prompt or response content in diagnostic traces are separate opt-ins. The plan also includes sanitized operational trace metadata by default.</Section>
      <div className="mt-5 flex flex-wrap gap-2.5 sm:mt-6 sm:gap-3">
        <Link href="/dashboard" className={cn(buttonVariants(), "min-h-11 text-sm")}>
          Open Cloud dashboard <ArrowRight aria-hidden="true" className="size-4" />
        </Link>
        <Link href="/download" className={cn(buttonVariants({ variant: "outline" }), "min-h-11 text-sm")}>
          Check beta availability
        </Link>
      </div>
    </PublicPage>
  );
}
