"use client";

import { useId, useRef, useState, type ReactNode } from "react";
import { CircleAlert } from "lucide-react";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { ConfirmDialog } from "@/components/patterns/confirm-dialog";
import { FormField } from "@/components/patterns/form-field";
import { apiMessage } from "@/lib/live-api";

export function Operation({ label, description, run, reason = false, destructive = false, children, disabled = false, submitDisabled = false, onCancel }: {
  label: string; description: string; run: (reason: string) => Promise<void>;
  reason?: boolean; destructive?: boolean; children?: ReactNode; disabled?: boolean; submitDisabled?: boolean;
  onCancel?: () => void;
}) {
  const [editing, setEditing] = useState(false);
  const [why, setWhy] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const inFlight = useRef(false);
  const reasonId = useId();
  if (reason && !editing) return <Button variant="outline" disabled={disabled} onClick={() => setEditing(true)}>{label}</Button>;
  return <div className={reason ? "w-full min-w-0 space-y-3" : "min-w-0 space-y-2"}>
    {children}
    {reason && <FormField id={reasonId} label="Reason">{(props) =>
      <Input {...props} maxLength={500} value={why} onChange={(event) => setWhy(event.target.value)} />
    }</FormField>}
    <div className="flex flex-wrap gap-2">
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
      {reason && <Button variant="ghost" disabled={busy} onClick={() => {
        onCancel?.();
        setEditing(false);
        setWhy("");
        setError("");
      }}>Cancel</Button>}
    </div>
    {busy && <p role="status" className="text-sm text-muted-foreground">Working…</p>}
    {error && <Alert variant="destructive"><CircleAlert aria-hidden="true" /><AlertDescription>{error}</AlertDescription></Alert>}
  </div>;
}
