"use client";

import { useState } from "react";
import { Waterfall } from "@/components/live/waterfall";
import { mockTrace } from "@/lib/services/mock-trace";
import { Button } from "@/components/ui/button";

export function MockWaterfall({ id, diagnostic = false }: { id: string; diagnostic?: boolean }) {
  const [consent, setConsent] = useState(false);
  return <Waterfall trace={mockTrace(id)}
    content={diagnostic && consent ? new Map([["tool", "Synthetic diagnostic text [REDACTED]"]]) : undefined}
    controls={diagnostic && <Button variant="outline" aria-pressed={consent} onClick={() => setConsent(!consent)}>
      {consent ? "Hide mock diagnostic content" : "Preview mock diagnostic consent"}
    </Button>} />;
}
