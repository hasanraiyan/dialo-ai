import Link from "next/link";

import { buttonVariants } from "@/components/ui/button";
import { publicMetadata } from "@/lib/public-metadata";
import { cn } from "@/lib/utils";

export const metadata = publicMetadata(
  "/",
  "Dialo | Android assistant and SIM dialer",
  "Make SIM calls, use chat or live voice, and choose the AI provider for each task.",
);

export default function HomePage() {
  return (
    <section aria-labelledby="dialo-intro" className="dialo-container py-12 sm:py-20 lg:py-28">
      <div className="max-w-3xl">
        <h1 id="dialo-intro" className="text-[clamp(2.2rem,5.2vw,4.75rem)] leading-[1.05] font-semibold tracking-[-0.055em] text-balance">
          Your Android assistant and <span className="text-brand-ink">SIM dialer</span>
        </h1>
        <p className="mt-5 max-w-xl text-base leading-relaxed text-muted-foreground sm:text-lg">
          Make calls through your SIM, talk to Dialo by chat or voice, and choose your models for chat,
          live voice, images, and speech-to-text in Android settings.
        </p>
        <Link href="/download" className={cn(buttonVariants({ variant: "outline" }), "mt-6 min-h-11")}>
          Check Android download status
        </Link>
      </div>
      <div className="mt-10 max-w-xl border-t border-border pt-5">
        <h2 className="font-semibold">Planned for Android</h2>
        <p className="mt-1 text-sm leading-relaxed text-muted-foreground sm:text-base">
          Find call notes and transcripts by meaning, with a selectable embedding model
          and an encrypted search index on your phone.
        </p>
      </div>
    </section>
  );
}
