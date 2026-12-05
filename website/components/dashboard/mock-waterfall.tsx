"use client";

export function MockWaterfall({ id }: { id: string; diagnostic?: boolean }) {
  return (
    <div className="rounded-lg border border-border bg-card p-4 text-sm text-muted-foreground">
      Trace preview {id} is no longer supported.
    </div>
  );
}
