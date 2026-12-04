"use client";

import * as React from "react";
import { Laptop, Moon, Sun } from "lucide-react";

import {
  useTheme,
  type ThemePreference,
} from "@/components/providers/theme-provider";
import { RadioGroup, RadioGroupItem } from "@/components/ui/radio-group";
import { cn } from "@/lib/utils";

const THEME_OPTIONS: ReadonlyArray<{
  value: ThemePreference;
  label: string;
  Icon: React.ComponentType<{ className?: string }>;
}> = [
  { value: "light", label: "Light", Icon: Sun },
  { value: "dark", label: "Dark", Icon: Moon },
  { value: "system", label: "System", Icon: Laptop },
];

export interface ThemeToggleProps {
  className?: string;
}

export function ThemeToggle({ className }: ThemeToggleProps) {
  const { theme, setTheme } = useTheme();

  return (
    <RadioGroup
      aria-label="Color theme"
      value={theme}
      onValueChange={setTheme}
      className={cn(
        "inline-flex w-auto shrink-0 items-center gap-0.5 rounded-lg border border-border bg-muted/60 p-0.5",
        className,
      )}
    >
      {THEME_OPTIONS.map(({ value, label, Icon }) => (
        <RadioGroupItem
          key={value}
          value={value}
          aria-label={`${label} theme`}
          title={`${label} theme`}
          className="min-h-9 min-w-9 cursor-pointer items-center justify-center gap-1.5 rounded-md px-2 text-xs font-medium text-muted-foreground transition-colors hover:text-foreground data-checked:bg-background data-checked:text-brand-ink"
        >
          <Icon className="size-4" aria-hidden="true" />
          <span className="hidden xl:inline">{label}</span>
        </RadioGroupItem>
      ))}
    </RadioGroup>
  );
}
