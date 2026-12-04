import { AudioLines, Phone, Shield } from "lucide-react";

import { PublicPage, Section, TextLink } from "@/components/public-page";
import { publicMetadata } from "@/lib/public-metadata";

const title = "Features";
const description = "Explore Dialo’s Android assistant, SIM dialer, and on-device controls.";

export const metadata = publicMetadata("/features", title, description);

export default function Page() {
  return (
    <PublicPage title={title} description={description}>
      <Section title="Native Android assistant" icon={AudioLines}>Use Dialo for chat and voice, or select it as your Android assistant on compatible devices. Device actions run on your phone and follow Android permissions and Dialo’s approval controls.</Section>
      <Section title="SIM calling" icon={Phone}>Dialo can act as the default phone app for calls through your SIM and carrier. Optional AI call handling depends on device compatibility, setup, and a supported voice provider. Ordinary SIM calling does not require Dialo Cloud.</Section>
      <Section title="Personal memory and privacy" icon={Shield}>Dialo keeps personal memory and files on the device. Model requests can include context you choose to share or authorize. <TextLink href="/privacy">Read the privacy draft</TextLink> for details about planned Cloud history and diagnostics.</Section>
    </PublicPage>
  );
}
