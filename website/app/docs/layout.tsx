import type { ReactNode } from "react";
import { DocsLayout } from "fumadocs-ui/layouts/docs";
import { RootProvider } from "fumadocs-ui/provider/next";
import { source } from "@/lib/source";
import "./docs.css";

function Wordmark() {
  return (
    <span className="flex items-center gap-2 font-semibold">
      Dialo Docs
    </span>
  );
}

export default function Layout({ children }: { children: ReactNode }) {
  return (
    <RootProvider theme={{ defaultTheme: "light", enableSystem: false }}>
      <DocsLayout
        tree={source.getPageTree()}
        nav={{ title: <Wordmark />, url: "/docs" }}
        links={[
          { text: "Download APK", url: "/download", external: false },
          { text: "Demo", url: "/demo", external: false },
          { text: "GitHub", url: "https://github.com/hasanraiyan/dialo-ai", external: true },
        ]}
        themeSwitch={{ enabled: true, mode: "light-dark" }}
      >
        {children}
      </DocsLayout>
    </RootProvider>
  );
}
