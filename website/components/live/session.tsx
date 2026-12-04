"use client";

import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import Link from "next/link";
import Script from "next/script";
import { ArrowLeft, CircleAlert, Shield } from "lucide-react";
import { Button, buttonVariants } from "@/components/ui/button";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Card, CardContent, CardHeader } from "@/components/ui/card";
import { LoadingState } from "@/components/patterns/state-view";
import { DashboardShell } from "@/components/shells/dashboard-shell";
import { ADMIN_DASHBOARD_NAV_ITEMS, USER_DASHBOARD_NAV_ITEMS } from "@/lib/navigation";
import { ApiError, LiveApi, apiMessage, type Profile } from "@/lib/live-api";

interface GoogleIdentity {
  initialize(config: { client_id: string; nonce: string; callback: (response: { credential: string }) => void }): void;
  renderButton(parent: HTMLElement, options: { type: "standard"; theme: "outline"; text: "continue_with" }): void;
}

declare global {
  interface Window {
    google?: { accounts: { id: GoogleIdentity } };
  }
}

const Session = createContext<{
  api: LiveApi; profile: Profile; googleClientId: string; broadcastSessionChange: () => void;
} | null>(null);

export function useSession() {
  const session = useContext(Session);
  if (!session) throw new Error("A live session is required.");
  return session;
}

export function GoogleProof({ api, clientId, deletion = false, submit }: {
  api: LiveApi; clientId: string; deletion?: boolean; submit: (proof: string) => Promise<void>;
}) {
  const element = useRef<HTMLDivElement>(null);
  const [ready, setReady] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [failure, setFailure] = useState("");
  const [busy, setBusy] = useState(false);
  const callback = useRef(submit);
  useEffect(() => { callback.current = submit; }, [submit]);

  useEffect(() => {
    const google = window.google?.accounts.id;
    const target = element.current;
    if (!ready || !google || !target) return;
    let active = true;
    let used = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    void api.challenge(deletion).then(({ nonce, expires_in }) => {
      if (!active) return;
      google.initialize({
        client_id: clientId, nonce, callback: ({ credential }) => {
          if (!active || used) return;
          used = true;
          target.replaceChildren();
          setBusy(true);
          void callback.current(credential).catch((error) => {
            if (active) setFailure(apiMessage(error));
          }).finally(() => { if (active) setBusy(false); });
        },
      });
      google.renderButton(target, { type: "standard", theme: "outline", text: "continue_with" });
      timer = setTimeout(() => {
        if (!active || used) return;
        used = true;
        target.replaceChildren();
        setFailure("The Google sign-in challenge expired.");
      }, expires_in * 1000);
    }).catch((error) => { if (active) setFailure(apiMessage(error)); });
    return () => { active = false; clearTimeout(timer); target.replaceChildren(); };
  }, [api, clientId, deletion, ready, attempt]);

  return <>
    <Script src="https://accounts.google.com/gsi/client" onReady={() => setReady(true)}
      onError={() => setFailure("Google Sign-In could not load. Reload the page to try again.")} />
    <div ref={element} className="min-h-10" />
    {busy && <p role="status" className="text-sm text-muted-foreground">Verifying with Dialo Cloud…</p>}
    {failure && <Alert variant="destructive"><CircleAlert aria-hidden="true" /><AlertDescription>{failure}</AlertDescription></Alert>}
    {failure && ready && <Button variant="outline" onClick={() => { setFailure(""); setAttempt(attempt + 1); }}>Try again</Button>}
  </>;
}

function AuthenticationLayout({ children }: { children: ReactNode }) {
  return <main className="flex min-h-dvh items-start justify-center bg-muted/20 px-4 py-8 sm:items-center sm:py-12">
    <div className="w-full max-w-md space-y-4">
      <Link href="/" className="inline-flex min-h-10 items-center gap-2 rounded-md text-sm font-medium text-muted-foreground hover:text-foreground">
        <ArrowLeft className="size-4" aria-hidden="true" /> Dialo home
      </Link>
      {children}
    </div>
  </main>;
}

export function LiveSession({ origin, googleClientId, admin, children }: {
  origin: string; googleClientId: string; admin?: boolean; children: ReactNode;
}) {
  const [profile, setProfile] = useState<Profile | null>(null);
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState("");
  const channel = useRef<BroadcastChannel | null>(null);
  const [api] = useState(() => new LiveApi(origin, () => setProfile(null)));

  useEffect(() => {
    if (typeof BroadcastChannel === "undefined") return;
    const connection = new BroadcastChannel("dialo-session:" + origin);
    channel.current = connection;
    connection.onmessage = (event) => {
      if (event.data === "session-changed") {
        api.clear();
        setLoading(false);
      }
    };
    return () => { channel.current = null; connection.close(); };
  }, [api, origin]);

  useEffect(() => {
    let active = true;
    void api.request<Profile>("/me").then((value) => {
      if (active) setProfile(value);
    }).catch((error) => {
      if (active && (!(error instanceof ApiError) || error.status !== 401)) setFailure(apiMessage(error));
    }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [api]);

  if (loading) return <AuthenticationLayout><LoadingState label="Restoring your session…" /></AuthenticationLayout>;
  if (!profile) return <AuthenticationLayout>
    <Card className="rounded-xl border border-border ring-0 [--card-spacing:--spacing(5)] sm:[--card-spacing:--spacing(7)]">
      <CardHeader className="gap-3">
        <span aria-hidden="true" className="grid size-10 place-items-center rounded-lg bg-primary text-lg font-bold text-primary-foreground">D</span>
        <h1 className="text-2xl leading-tight font-semibold tracking-tight sm:text-3xl">Sign in to Dialo Cloud</h1>
        <p className="text-sm leading-relaxed text-muted-foreground">Use the same Google account you use on Android.</p>
      </CardHeader>
      <CardContent className="space-y-3">
        {failure && <Alert variant="destructive"><CircleAlert aria-hidden="true" /><AlertDescription>{failure}</AlertDescription></Alert>}
        <GoogleProof api={api} clientId={googleClientId} submit={async (proof) => {
          setProfile(await api.signIn(proof));
          channel.current?.postMessage("session-changed");
          setFailure("");
        }} />
      </CardContent>
    </Card>
  </AuthenticationLayout>;
  if (admin && profile.role === "user") return <AuthenticationLayout>
    <Card className="rounded-xl border border-border ring-0 [--card-spacing:--spacing(5)] sm:[--card-spacing:--spacing(7)]">
      <CardHeader className="gap-3">
        <span className="grid size-10 place-items-center rounded-lg bg-muted text-foreground"><Shield className="size-5" aria-hidden="true" /></span>
        <h1 className="text-2xl leading-tight font-semibold tracking-tight sm:text-3xl">Admin access required</h1>
      </CardHeader>
      <CardContent><Link href="/dashboard" className={buttonVariants({ variant: "outline" })}>Go to your dashboard</Link></CardContent>
    </Card>
  </AuthenticationLayout>;
  const role = profile.role === "super_admin" ? "Super Admin" : profile.role === "admin" ? "Admin" : "User";
  return <Session.Provider value={{ api, profile, googleClientId, broadcastSessionChange: () => channel.current?.postMessage("session-changed") }}>
    <DashboardShell areaLabel={admin ? "Admin Console" : "Dialo Cloud"} roleBadge={role}
      navItems={admin ? ADMIN_DASHBOARD_NAV_ITEMS : USER_DASHBOARD_NAV_ITEMS.filter(({ href }) => href !== "/dashboard/sign-in")}>
      {children}
    </DashboardShell>
  </Session.Provider>;
}
