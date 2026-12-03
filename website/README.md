# Dialo Cloud Website (`website/`)

Dialo’s public Android and Cloud beta website, built with Next.js, TypeScript, Tailwind CSS v4, and shadcn/ui.

## Public pages

The public site is prerendered and requires no backend configuration. It includes the overview at `/`, product features at `/features`, the Cloud and BYOK comparison at `/cloud`, download and preregistration status at `/download`, setup at `/docs`, draft legal pages at `/privacy` and `/terms`, and support at `/support`.

- Keep download and signup status in `app/(public)/download/page.tsx` until official destinations and beta availability are verified.
- Have the owner review the privacy and terms drafts before launch. Confirm provider disclosures, retention and deletion details, and private support contact information.
- The canonical origin in `app/layout.tsx` uses the website domain planned in `backend/PLAN.md`. Confirm domain ownership and HTTPS before deployment. Public pages share a generated social preview at `/opengraph-image`.
- For a release smoke test, run `pnpm build` and `pnpm start`. Visit every public route and verify the preview image loads. On a narrow viewport, tab from the skip link into the navigation drawer, open it, follow a link, and confirm it closes. Repeat on desktop and check light, dark, and system theme selections.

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
