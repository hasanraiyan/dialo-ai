import Link from "next/link";
import { redirect } from "next/navigation";

// Set NEXT_PUBLIC_DEMO_URL in env or replace this string once the demo video/link is ready.
const DEMO_URL = process.env.NEXT_PUBLIC_DEMO_URL?.trim() || "";

export default function DemoRedirectPage() {
  if (DEMO_URL) {
    redirect(DEMO_URL);
  }

  return (
    <main className="mx-auto flex min-h-screen max-w-2xl flex-col items-center justify-center px-6 py-16 text-center">
      <span className="mb-4 rounded-full border border-neutral-200 px-3 py-1 text-xs font-medium text-neutral-600 dark:border-neutral-800 dark:text-neutral-300">
        Dialo Demo
      </span>
      <h1 className="mb-3 text-3xl font-semibold tracking-tight">
        Demo video coming soon
      </h1>
      <p className="mb-8 text-base text-neutral-600 dark:text-neutral-400">
        The Dialo walkthrough is being uploaded and will be available at this
        link shortly.
      </p>
      <div className="flex flex-wrap items-center justify-center gap-3">
        <Link
          href="/"
          className="rounded-lg bg-neutral-900 px-4 py-2 text-sm font-medium text-white hover:bg-neutral-800 dark:bg-white dark:text-neutral-900 dark:hover:bg-neutral-200"
        >
          Back to Dialo
        </Link>
        <a
          href="https://github.com/hasanraiyan/dialo-ai"
          target="_blank"
          rel="noreferrer"
          className="rounded-lg border border-neutral-300 px-4 py-2 text-sm font-medium hover:bg-neutral-50 dark:border-neutral-700 dark:hover:bg-neutral-900"
        >
          GitHub Repo
        </a>
      </div>
    </main>
  );
}
