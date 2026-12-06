import Link from "next/link";

const DEMO_ASSET_URL =
  "https://github.com/hasanraiyan/dialo-ai/releases/download/v0.1.0/Dialo.Track.1.Demo.mp4";

export default function DemoPage() {
  return (
    <main className="mx-auto flex min-h-screen max-w-4xl flex-col items-center justify-center px-6 py-14 text-center">
      <span className="mb-4 rounded-full border border-neutral-200 px-3 py-1 text-xs font-medium text-neutral-600 dark:border-neutral-800 dark:text-neutral-300">
        Dialo · Track 1 Demo
      </span>
      <h1 className="mb-3 text-3xl font-semibold tracking-tight">
        Dialo Demo Walkthrough
      </h1>
      <p className="mb-6 max-w-2xl text-base text-neutral-600 dark:text-neutral-400">
        AI-native Android dialer powered by Superlinked SIE (chat, tool calling,
        STT &amp; embeddings), live voice calling, PDF/Word RAG, and OAuth 2.1 +
        MCP remote calling.
      </p>

      <div className="mb-8 w-full overflow-hidden rounded-2xl border border-neutral-200 bg-black shadow-sm dark:border-neutral-800">
        <video
          controls
          playsInline
          preload="metadata"
          className="aspect-video w-full"
        >
          <source src="/demo.mp4" type="video/mp4" />
          <source src={DEMO_ASSET_URL} type="video/mp4" />
        </video>
      </div>

      <div className="flex flex-wrap items-center justify-center gap-3">
        <Link
          href="/download"
          className="rounded-lg bg-neutral-900 px-4 py-2 text-sm font-medium text-white hover:bg-neutral-800 dark:bg-white dark:text-neutral-900 dark:hover:bg-neutral-200"
        >
          Download Android APK (v0.1.4)
        </Link>
        <a
          href={DEMO_ASSET_URL}
          target="_blank"
          rel="noreferrer"
          className="rounded-lg border border-neutral-300 px-4 py-2 text-sm font-medium hover:bg-neutral-50 dark:border-neutral-700 dark:hover:bg-neutral-900"
        >
          Download Demo MP4
        </a>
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
