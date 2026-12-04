"use client";

import { useRef, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import { apiMessage } from "@/lib/live-api";

export function Operation({ label, description, run, reason = false, destructive = false, children, disabled = false, submitDisabled = false }: {
  label: string; description: string; run: (reason: string) => Promise<void>;
  reason?: boolean; destructive?: boolean; children?: ReactNode; disabled?: boolean; submitDisabled?: boolean;
}) {
  const [editing, setEditing] = useState(false);
  const [why, setWhy] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  if (reason && !editing) return <Button variant="outline" disabled={disabled} onClick={() => setEditing(true)}>{label}</Button>;
  return <div className="space-y-2">
    {children}
    {reason && <label className="block text-sm">Reason<Input maxLength={500} value={why} onChange={(event) => setWhy(event.target.value)} /></label>}
    <ConfirmDialog triggerLabel={label} title={label + "?"} description={description}
      triggerDisabled={disabled || submitDisabled || busy || (reason && !why.trim())} confirmDisabled={busy || disabled || submitDisabled}
      confirmVariant={destructive ? "destructive" : "default"}
      onConfirm={async () => {
        if (inFlight.current) return;
        inFlight.current = true;
        setBusy(true);
        setError("");
        try {
          await run(why.trim());
          setEditing(false);
          setWhy("");
        } catch (failure) {
          setError(failure instanceof TypeError ? failure.message : apiMessage(failure));
        } finally { inFlight.current = false; setBusy(false); }
      }} />
    {reason && <Button variant="ghost" disabled={busy} onClick={() => { setEditing(false); setWhy(""); setError(""); }}>Cancel</Button>}
    {busy && <p role="status">Working…</p>}
    {error && <p role="alert">{error}</p>}
  </div>;
}
