import { Cloud, Download } from "lucide-react";

import { PublicPage, Section, TextLink, REPOSITORY_URL } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Android download";
const description = "Check the status of official Dialo Android downloads.";

export const metadata = publicMetadata("/download", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <Section title="Android download pending" icon={Download}>An official Android download link is pending verification. <TextLink href={REPOSITORY_URL}>Read the Android project and build documentation on GitHub</TextLink>.</Section>
      <Section title="Dialo Cloud deprecated" icon={Cloud}>Dialo Cloud has no planned release due to high response latency. Use your own AI provider key on Android.</Section>
    </PublicPage>
  );
}
