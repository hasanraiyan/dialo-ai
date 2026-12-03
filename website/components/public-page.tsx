import Link from "next/link";
import type { ReactNode } from "react";

export const REPOSITORY_URL = "https://github.com/hasanraiyan/dialo-ai";

export function PublicPage({ title, description, children }: {
  title: string;
  description: string;
  children: ReactNode;
}) {
  return (
    <article className="dialo-container py-12 sm:py-20">
      <div className="max-w-3xl space-y-8">
        <header className="space-y-3">
          <h1 className="dialo-heading-1">{title}</h1>
          <p className="text-lg text-muted-foreground">{description}</p>
        </header>
        {children}
      </div>
    </article>
  );
}

export function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="space-y-2 rounded-2xl border border-border bg-card p-5 text-card-foreground sm:p-6">
      <h2 className="dialo-heading-2">{title}</h2>
      <p className="leading-relaxed text-muted-foreground">{children}</p>
    </section>
  );
}

export function TextLink({ href, children }: { href: string; children: ReactNode }) {
  return <Link href={href} className="font-medium text-foreground underline underline-offset-4">{children}</Link>;
}

export function DraftNotice() {
  return (
    <p className="rounded-lg border border-border bg-muted p-4 font-medium">
      Draft for owner review before publication.
    </p>
  );
}
