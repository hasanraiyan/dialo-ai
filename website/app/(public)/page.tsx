import Link from "next/link";
import { KeyRound, Phone, Smartphone } from "lucide-react";

import { buttonVariants } from "@/components/ui/button";
import { Card, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { publicMetadata } from "@/lib/public-metadata";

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
      <section className="border-b border-border bg-linear-to-br from-muted/70 to-background py-16 sm:py-28">
        <div className="dialo-container">
          <div className="max-w-3xl space-y-6">
            <h1 className="dialo-heading-1 text-balance sm:text-6xl">An Android assistant and SIM dialer in one app</h1>
            <p className="max-w-xl text-lg leading-relaxed text-muted-foreground">
              Talk to your assistant, make calls through your SIM, and choose how Dialo connects to AI models.
            </p>
            <div className="flex flex-wrap gap-3">
              <Link href="/download" className={buttonVariants({ size: "lg" })}>Check beta availability</Link>
              <Link href="/features" className={buttonVariants({ size: "lg", variant: "outline" })}>Explore features</Link>
            </div>
          </div>
        </div>
      </section>
      <section aria-labelledby="phone-features" className="dialo-container space-y-6 py-12 sm:py-16">
        <h2 id="phone-features" className="dialo-heading-2">What Dialo does</h2>
        <div className="grid gap-4 md:grid-cols-3">
          {features.map(({ icon: Icon, title, description }) => (
            <Card key={title}>
              <CardHeader>
                <Icon className="size-6" aria-hidden="true" />
                <CardTitle className="mt-2">{title}</CardTitle>
                <CardDescription className="text-base">{description}</CardDescription>
              </CardHeader>
            </Card>
          ))}
        </div>
        <Link href="/cloud" className={buttonVariants({ variant: "outline" })}>Compare Cloud and BYOK</Link>
      </section>
    </>
  );
}
