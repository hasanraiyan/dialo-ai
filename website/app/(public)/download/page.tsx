import { BookOpen, Cloud, Download, ShieldCheck, Sparkles } from "lucide-react";

import { PublicPage, Section, TextLink, REPOSITORY_URL } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const APK_RELEASE_PAGE = `${REPOSITORY_URL}/releases/tag/v0.1.0`;
const APK_DOWNLOAD_URL = `${REPOSITORY_URL}/releases/download/v0.1.0/dialo-release.apk`;
const SETUP_GUIDE_URL = `${REPOSITORY_URL}/blob/main/SETUP.md`;

const title = "Android download";
const description = "Download the signed Dialo Android APK (v0.1.0) and follow the setup guide.";

export const metadata = publicMetadata("/download", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <Section title="Download Dialo v0.1.0 (Signed Android APK)" icon={Download}>
        <p className="mb-4">
          Download the signed release APK (<code>com.simaigateway.companion</code>, Android 8.0+ / API 26+) directly from GitHub Releases:
        </p>
        <div className="mb-3 flex flex-wrap gap-3">
          <a
            href={APK_DOWNLOAD_URL}
            className="inline-flex items-center gap-2 rounded-lg bg-neutral-900 px-4 py-2 text-sm font-medium text-white hover:bg-neutral-800 dark:bg-white dark:text-neutral-900 dark:hover:bg-neutral-200"
          >
            <Download className="h-4 w-4" />
            Download dialo-release.apk (v0.1.0)
          </a>
          <a
            href={APK_RELEASE_PAGE}
            target="_blank"
            rel="noreferrer"
            className="inline-flex items-center gap-2 rounded-lg border border-neutral-300 px-4 py-2 text-sm font-medium hover:bg-neutral-50 dark:border-neutral-700 dark:hover:bg-neutral-900"
          >
            View Release Notes
          </a>
        </div>
        <p className="text-sm text-neutral-600 dark:text-neutral-400">
          When opening the APK on Android, allow installing unknown apps from your browser/Files app if prompted.
        </p>
      </Section>

      <Section title="Permissions & AI Audio Helper Setup" icon={ShieldCheck}>
        <ol className="list-decimal space-y-2 pl-5">
          <li>Open <strong>Dialo → More (⋮) → Settings → Setup &amp; Audio Helper</strong>.</li>
          <li>Tap <strong>Allow permissions</strong> (Phone, Call Logs, Contacts, Microphone, Notifications) and set <strong>Dialo Phone</strong> as your <strong>Default phone app</strong>.</li>
          <li>For AI call audio (optional, requires Wi-Fi): enable <strong>Developer options</strong> (tap Build number 7×) and <strong>Wireless debugging</strong>, tap <strong>Pair</strong> in Dialo, open <strong>Pair device with pairing code</strong>, enter the 6-digit code in the <strong>Dialo pairing</strong> notification, then tap <strong>Start helper</strong>.</li>
          <li>Run 1–2 test AI calls; if the caller&apos;s voice isn&apos;t heard by the AI, toggle <strong>Who the AI listens to</strong> under <strong>Settings → AI → Voice call options</strong>.</li>
        </ol>
      </Section>

      <Section title="Configure Superlinked SIE & Live Voice" icon={Sparkles}>
        <ul className="list-disc space-y-2 pl-5">
          <li><strong>Chat, STT &amp; Embeddings (Superlinked SIE):</strong> Add your SIE key under <strong>Settings → AI → Add provider → Superlinked SIE</strong>, then pick <code>deepseek-ai/DeepSeek-V4.1-Flash-1017</code> (Chat), <code>openai/whisper-large-v3-turbo</code> (Speech-to-text), and <code>BAAI/bge-m3</code> (Embedding model for semantic call search &amp; PDF/Word RAG).</li>
          <li><strong>Live Voice Calls (Gemini / OpenAI):</strong> Add Google Gemini or OpenAI and select a realtime voice model (e.g. <code>gemini-4-live</code>) under <strong>Voice calls</strong>.</li>
        </ul>
      </Section>

      <Section title="Full Setup Guide & Source" icon={BookOpen}>
        <TextLink href={SETUP_GUIDE_URL}>Read the full step-by-step Setup Guide (with screenshots)</TextLink> or browse the <TextLink href={REPOSITORY_URL}>Dialo GitHub repository</TextLink>.
      </Section>

      <Section title="Dialo Cloud deprecated" icon={Cloud}>Dialo Cloud has no planned release due to high response latency. Use your own AI provider key on Android.</Section>
    </PublicPage>
  );
}
