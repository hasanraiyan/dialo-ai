"use client";

import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import Link from "next/link";
import Script from "next/script";
import { Button } from "@/components/ui/button";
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
    <div ref={element} />
    {busy && <p role="status">Verifying with Dialo Cloud…</p>}
    {failure && <p role="alert">{failure}</p>}
    {failure && ready && <Button variant="outline" onClick={() => { setFailure(""); setAttempt(attempt + 1); }}>Try again</Button>}
  </>;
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

  if (loading) return <main className="p-8" role="status">Restoring your session…</main>;
  if (!profile) return <main className="mx-auto max-w-lg space-y-4 p-8">
    <h1 className="text-2xl font-semibold">Sign in to Dialo Cloud</h1>
    <p>Use the same Google account you use on Android.</p>
    {failure && <p role="alert">{failure}</p>}
    <GoogleProof api={api} clientId={googleClientId} submit={async (proof) => {
      setProfile(await api.signIn(proof));
      channel.current?.postMessage("session-changed");
      setFailure("");
    }} />
  </main>;
  if (admin && profile.role === "user") return <main className="p-8">
    <h1 className="text-xl font-semibold">Admin access required</h1>
    <Link href="/dashboard" className="underline">Go to your dashboard</Link>
  </main>;
  const role = profile.role === "super_admin" ? "Super Admin" : profile.role === "admin" ? "Admin" : "User";
  return <Session.Provider value={{ api, profile, googleClientId, broadcastSessionChange: () => channel.current?.postMessage("session-changed") }}>
    <DashboardShell areaLabel={admin ? "Admin Console" : "Dialo Cloud"} roleBadge={role}
      navItems={admin ? ADMIN_DASHBOARD_NAV_ITEMS : USER_DASHBOARD_NAV_ITEMS.filter(({ href }) => href !== "/dashboard/sign-in")}>
      {children}
    </DashboardShell>
  </Session.Provider>;
}
