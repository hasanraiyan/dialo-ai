# Dialo Cloud Website (`website/`)

Phase 11A foundation and design system for Dialo Cloud, built with Next.js, TypeScript, Tailwind CSS v4, and shadcn/ui.

## Scope & Implementation Boundaries

- **Included in Phase 11A:**
  - Design tokens, typography, spacing, and `light` / `dark` / `system` themes (`components/providers/theme-provider.tsx`, `components/theme-toggle.tsx`).
  - Responsive public (`/`), user dashboard (`/dashboard`), and admin console (`/admin`) layout shells (`components/shells/`).
  - Accessible form, table, confirmation dialog, and `loading` / `empty` / `error` / `disabled` state components (`components/patterns/`).
  - Typed service interfaces and deterministic mock fixtures (`lib/services/`).
  - Environment validation (`lib/env.ts`, `.env.example`).
- **Explicitly excluded in Phase 11A:**
  - Live backend API calls, production secrets, real Google Sign-In, web AI chat/playground, or payment/billing UI.
  - Mock role badges (`User (Mock)`, `Admin (Mock)`) are development previews only and not a production authorization mechanism.

## Commands

Run from `website/` (or with `pnpm --dir website <script>` from the repo root):

```bash
pnpm install
pnpm dev
pnpm lint
pnpm typecheck
pnpm test
pnpm build
```

## Environment Variables

See [`.env.example`](./.env.example). By default `NEXT_PUBLIC_DATA_MODE=mock` and no secrets or backend URLs are required.
