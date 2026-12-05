"use client";

import { useState } from "react";
import { useSearchParams } from "next/navigation";
import { CircleAlert, PhoneCall, ShieldCheck } from "lucide-react";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader } from "@/components/ui/card";
import { apiMessage } from "@/lib/live-api";
import { useSession } from "./session";

const SCOPE_LABELS: Record<string, { title: string; description: string }> = {
  "devices:read": {
    title: "View device availability",
    description: "Discover authorized phones, SIMs, and readiness status.",
  },
  "calls:read": {
    title: "Read requested call summaries",
    description: "Check call progress, outcomes, and summaries for calls requested by this client.",
  },
  "calls:write": {
    title: "Request and cancel phone calls",
    description: "Place AI-powered phone calls through your phone and cancel active remote calls.",
  },
  "calls:schedule": {
    title: "Schedule future calls",
    description: "Schedule AI-powered calls for a future date and time.",
  },
  "transcripts:read": {
    title: "Access full call transcripts",
    description: "Read speaker-labelled conversation transcripts for requested calls.",
  },
};

export function OAuthConsentView() {
  const { api, profile } = useSession();
  const params = useSearchParams();

  const clientId = params.get("client_id") ?? "";
  const clientName = params.get("client_name") || clientId || "External AI Client";
  const redirectUri = params.get("redirect_uri") ?? "";
  const codeChallenge = params.get("code_challenge") ?? "";
  const state = params.get("state") ?? undefined;
  const resource = params.get("resource") ?? undefined;
  const requestedScopes = (params.get("scope") ?? "devices:read calls:read calls:write")
    .split(/\s+/)
    .map((s) => s.trim())
    .filter((s) => s in SCOPE_LABELS);

  const [selectedScopes, setSelectedScopes] = useState<string[]>(
    requestedScopes.length > 0 ? requestedScopes : ["devices:read", "calls:read", "calls:write"]
  );
  const [requireApproval, setRequireApproval] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState("");

  const missingParams = !clientId || !redirectUri || !codeChallenge;

  function toggleScope(scope: string) {
    setSelectedScopes((prev) =>
      prev.includes(scope) ? prev.filter((item) => item !== scope) : [...prev, scope]
    );
  }

  async function submitDecision(approved: boolean) {
    if (missingParams) return;
    setError("");
    setSubmitting(true);
    try {
      const res = await api.oauthConsent({
        client_id: clientId,
        redirect_uri: redirectUri,
        code_challenge: codeChallenge,
        code_challenge_method: "S256",
        scopes: selectedScopes.length > 0 ? selectedScopes : ["devices:read"],
        state,
        resource,
        require_call_approval: requireApproval,
        approved,
      });
      window.location.assign(res.redirect_to);
    } catch (err) {
      setError(apiMessage(err));
      setSubmitting(false);
    }
  }

  return (
    <main className="mx-auto flex min-h-dvh w-full max-w-lg items-center px-4 py-10">
      <Card className="w-full">
        <CardHeader className="space-y-2">
          <div className="flex items-center gap-2 text-sm font-medium text-muted-foreground">
            <PhoneCall className="size-4" aria-hidden="true" />
            <span>Dialo Telephony Authorization</span>
          </div>
          <h1 className="text-xl font-semibold tracking-tight">
            Authorize {clientName}
          </h1>
          <p className="text-sm text-muted-foreground">
            Signed in as <span className="font-medium text-foreground">{profile.email ?? profile.display_name ?? "your Google account"}</span>.
            Choose which telephony permissions to grant to this AI client.
          </p>
        </CardHeader>
        <CardContent className="space-y-5">
          {missingParams ? (
            <Alert variant="destructive">
              <CircleAlert aria-hidden="true" />
              <AlertDescription>
                Missing required OAuth parameters (client_id, redirect_uri, or code_challenge).
              </AlertDescription>
            </Alert>
          ) : (
            <>
              <div className="space-y-2">
                {Object.entries(SCOPE_LABELS).map(([scope, info]) => {
                  const checked = selectedScopes.includes(scope);
                  return (
                    <label
                      key={scope}
                      className="flex cursor-pointer items-start gap-3 rounded-lg border p-3 hover:bg-muted/40"
                    >
                      <input
                        type="checkbox"
                        className="mt-1 size-4"
                        checked={checked}
                        onChange={() => toggleScope(scope)}
                      />
                      <div className="space-y-0.5">
                        <div className="text-sm font-medium">{info.title}</div>
                        <div className="text-xs text-muted-foreground">{info.description}</div>
                      </div>
                    </label>
                  );
                })}
              </div>

              <label className="flex cursor-pointer items-start gap-3 rounded-lg border bg-muted/20 p-3">
                <input
                  type="checkbox"
                  className="mt-1 size-4"
                  checked={requireApproval}
                  onChange={(e) => setRequireApproval(e.target.checked)}
                />
                <div className="space-y-0.5">
                  <div className="flex items-center gap-1.5 text-sm font-medium">
                    <ShieldCheck className="size-4" aria-hidden="true" />
                    <span>Require approval on phone before placing calls</span>
                  </div>
                  <div className="text-xs text-muted-foreground">
                    Recommended: calls wait for your confirmation unless you uncheck this.
                  </div>
                </div>
              </label>

              {error && (
                <Alert variant="destructive">
                  <CircleAlert aria-hidden="true" />
                  <AlertDescription>{error}</AlertDescription>
                </Alert>
              )}

              <div className="flex items-center justify-end gap-3 pt-2">
                <Button
                  type="button"
                  variant="outline"
                  disabled={submitting}
                  onClick={() => void submitDecision(false)}
                >
                  Deny
                </Button>
                <Button
                  type="button"
                  disabled={submitting || selectedScopes.length === 0}
                  onClick={() => void submitDecision(true)}
                >
                  {submitting ? "Authorizing…" : "Approve"}
                </Button>
              </div>
            </>
          )}
        </CardContent>
      </Card>
    </main>
  );
}
