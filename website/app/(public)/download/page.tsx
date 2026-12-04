import { Cloud, Download } from "lucide-react";

import { PublicPage, Section, TextLink, REPOSITORY_URL } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Download and beta access";
const description = "Check the status of official Android downloads and Dialo Cloud beta preregistration.";

export const metadata = publicMetadata("/download", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <Section title="Android download pending" icon={Download}>An official Android download link is pending verification. <TextLink href={REPOSITORY_URL}>Read the Android project and build documentation on GitHub</TextLink>.</Section>
      <Section title="Cloud preregistration pending" icon={Cloud}>Dialo Cloud beta preregistration is currently closed. An official signup link will appear here once it is verified.</Section>
    </PublicPage>
  );
}
