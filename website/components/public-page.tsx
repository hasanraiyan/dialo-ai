import Link from "next/link";
import { Info, type LucideIcon } from "lucide-react";
import type { ReactNode } from "react";

import { Alert, AlertTitle } from "@/components/ui/alert";
import { Card, CardContent, CardHeader } from "@/components/ui/card";

export const REPOSITORY_URL = "https://github.com/hasanraiyan/dialo-ai";

export function PublicPage({ title, description, children }: {
  title: string;
  description: string;
  children: ReactNode;
}) {
  return (
    <article>
      <header className="border-b border-border bg-brand-subtle/55">
        <div className="dialo-container space-y-3 py-9 sm:space-y-4 sm:py-14 lg:py-16">
          <h1 className="max-w-5xl text-[clamp(2.15rem,5vw,4rem)] leading-[1.08] font-semibold tracking-[-0.045em] text-balance">{title}</h1>
          <p className="max-w-2xl text-base leading-relaxed text-muted-foreground sm:text-lg">{description}</p>
        </div>
      </header>
      <div className="dialo-container py-7 sm:py-10 lg:py-12">
        <div className="max-w-4xl">
          {children}
        </div>
      </div>
    </article>
  );
}

export function Section({ title, icon: Icon, card = false, children }: {
  title: string;
  icon?: LucideIcon;
  card?: boolean;
  children: ReactNode;
}) {
  const heading = (
    <div className="flex min-w-0 items-start gap-3">
      {Icon && <Icon aria-hidden="true" className="mt-0.5 size-5 shrink-0 text-brand-ink" />}
      <h2 className="text-lg leading-snug font-semibold tracking-tight sm:text-xl">{title}</h2>
    </div>
  );
  const content = (
    <p className="min-w-0 max-w-[66ch] text-base leading-relaxed text-muted-foreground">
      {children}
    </p>
  );
  if (card) {
    return (
      <Card className="min-w-0 gap-2 bg-card [--card-spacing:--spacing(5)] sm:[--card-spacing:--spacing(6)]">
        <CardHeader>{heading}</CardHeader>
        <CardContent>{content}</CardContent>
      </Card>
    );
  }

  return (
    <section className="grid grid-cols-1 gap-2 border-b border-border py-5 first:pt-0 sm:gap-3 sm:py-6 md:grid-cols-[minmax(0,14rem)_minmax(0,1fr)] md:gap-8">
      {heading}
      {content}
    </section>
  );
}

export function TextLink({ href, children }: { href: string; children: ReactNode }) {
  return <Link href={href} className="rounded-sm font-medium text-brand-ink underline decoration-current/60 underline-offset-4 hover:decoration-current">{children}</Link>;
}

export function DraftNotice() {
  return (
    <Alert role="note" className="mb-2 items-center rounded-md bg-brand-subtle px-4 py-3 text-brand-ink">
      <Info aria-hidden="true" />
      <AlertTitle className="text-sm">Draft for owner review before publication.</AlertTitle>
    </Alert>
  );
}
