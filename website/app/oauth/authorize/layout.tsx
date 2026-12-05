import { Suspense, type ReactNode } from "react";
import type { Metadata } from "next";

import { LiveSession } from "@/components/live/session";
import { LoadingState } from "@/components/patterns/state-view";
import { dashboardMode } from "@/app/dashboard/_preview";

export const metadata: Metadata = {
  title: "Authorize Dialo Access",
  robots: { index: false, follow: false },
};

async function GatedOAuthLayout({ children }: { children: ReactNode }) {
  const mode = await dashboardMode();
  if (mode.kind === "api") {
    return (
      <LiveSession origin={mode.origin} googleClientId={mode.googleClientId}>
        {children}
      </LiveSession>
    );
  }
  return (
    <main className="mx-auto max-w-lg p-6 text-sm text-muted-foreground">
      OAuth authorization requires NEXT_PUBLIC_DATA_MODE=api and a configured Dialo Cloud backend.
    </main>
  );
}

export default function OAuthAuthorizeLayout({ children }: { children: ReactNode }) {
  return (
    <Suspense
      fallback={
        <div className="mx-auto w-full max-w-lg p-6">
          <LoadingState label="Loading authorization" />
        </div>
      }
    >
      <GatedOAuthLayout>{children}</GatedOAuthLayout>
    </Suspense>
  );
}
