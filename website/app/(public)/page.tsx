import Link from "next/link";
import { ArrowRight, KeyRound, Phone, Smartphone } from "lucide-react";

import { buttonVariants } from "@/components/ui/button";
import { publicMetadata } from "@/lib/public-metadata";
import { cn } from "@/lib/utils";

export const metadata = publicMetadata(
  "/",
  "Dialo | Android assistant and SIM dialer",
  "Explore Dialo’s native Android assistant, SIM calling, and provider choices. Check the status of the planned Dialo Cloud beta.",
);

const features = [
  { icon: Smartphone, title: "Android assistant", description: "Use chat or voice and authorize supported actions on your device." },
  { icon: Phone, title: "SIM dialer", description: "Make and manage calls through your phone’s SIM and carrier." },
  { icon: KeyRound, title: "Your choice of AI provider", description: "Connect your own provider key or follow the planned Dialo Cloud beta for managed model access." },
];

export default function HomePage() {
  return (
    <>
      <section aria-labelledby="dialo-intro" className="border-b border-border">
        <div className="dialo-container grid gap-8 py-8 sm:gap-10 sm:py-12 md:grid-cols-[minmax(0,1.2fr)_minmax(16rem,0.8fr)] md:items-end lg:gap-14 lg:py-20">
          <div>
            <h1 id="dialo-intro" className="text-[clamp(2.2rem,5.2vw,4.75rem)] leading-[1.05] font-semibold tracking-[-0.055em] text-balance">
              An Android assistant and <span className="text-brand-ink">SIM dialer</span> in one app
            </h1>
          </div>
          <div className="max-w-[35rem] space-y-5 sm:space-y-6 md:justify-self-end md:border-l md:border-border md:pb-1 md:pl-6 lg:pl-8">
            <p className="max-w-[35rem] text-base leading-relaxed text-muted-foreground sm:text-lg">
              Talk to your assistant, make calls through your SIM, and choose how Dialo connects to AI models.
            </p>
            <div className="flex flex-wrap gap-2.5 sm:gap-3">
              <Link href="/download" className={cn(buttonVariants({ size: "lg" }), "h-auto min-h-11 max-w-full text-sm whitespace-normal")}>
                Check beta availability <ArrowRight aria-hidden="true" className="size-4" />
              </Link>
              <Link href="/features" className={cn(buttonVariants({ size: "lg", variant: "outline" }), "h-auto min-h-11 max-w-full text-sm whitespace-normal")}>
                Explore features
              </Link>
            </div>
          </div>
        </div>
      </section>
      <section aria-labelledby="phone-features" className="dialo-container py-10 sm:py-14 lg:py-18">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-x-6 gap-y-2 sm:mb-6">
          <h2 id="phone-features" className="text-2xl font-semibold tracking-tight sm:text-3xl">What Dialo does</h2>
          <Link href="/cloud" className="inline-flex min-h-11 max-w-full items-center gap-2 rounded-sm text-sm font-semibold text-brand-ink hover:underline hover:underline-offset-4">
            Compare Cloud and BYOK <ArrowRight aria-hidden="true" className="size-4 shrink-0" />
          </Link>
        </div>
        <ul className="grid divide-y divide-border border-y border-border md:grid-cols-3 md:divide-x md:divide-y-0">
          {features.map(({ icon: Icon, title, description }) => (
            <li key={title} className="flex min-w-0 gap-4 py-5 md:flex-col md:gap-3 md:p-5 md:first:pl-0 lg:p-6">
              <div className="grid size-10 shrink-0 place-items-center rounded-md bg-brand-subtle text-brand-ink">
                <Icon className="size-5" aria-hidden="true" />
              </div>
              <div className="min-w-0 space-y-1">
                <h3 className="text-base font-semibold tracking-tight lg:text-lg">{title}</h3>
                <p className="max-w-sm text-sm leading-relaxed text-muted-foreground sm:text-base">{description}</p>
              </div>
            </li>
          ))}
        </ul>
      </section>
    </>
  );
}
