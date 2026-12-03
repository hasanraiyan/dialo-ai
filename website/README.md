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

Use Node.js 24 LTS (24.15 or later) and the `pnpm@12.15.0` version in `package.json`. Run from `website/` or use `pnpm --dir website <script>` from the repo root. If an older Corepack expects `pnpm.cjs`, use the matching standalone pnpm release.

```bash
pnpm install --frozen-lockfile
pnpm dev
pnpm lint
pnpm typecheck
pnpm exec tsc --noEmit
pnpm test
pnpm build
```

## Phase 11C user dashboard preview

Set `DIALO_ENABLE_DASHBOARD_PREVIEW=true` in `website/.env.local` before starting the development server and visit `/dashboard`. The server requires mock data mode and either local Next.js development or a Vercel Preview deployment. A production build served locally and a Vercel production deployment show the unavailable page even if the flag is set. An explicit `NEXT_PUBLIC_APP_ENV=production` also disables the preview.

The dashboard links to Credits, AI Models, Usage, Transactions, Conversations, Sessions, Profile, Preferences, and Account. Open Traces for Phase 11E metadata placeholders and Sign-in for the Google button preview. The Google control is disabled until the integration phase. The preview never creates authentication state or contacts a Dialo backend.

The dashboard provider creates one `createMockServices()` instance per mounted tab. Route navigation preserves preference changes, conversation deletions, and secondary-session revocations. Reloading or opening a new tab starts with the original deterministic fixtures. The **Preview data** control switches between representative fixtures and loading, empty, and error scenarios. Use **Try again** to return to the fixtures while keeping changes made in that tab.

- The starter grant is 1,000 Dialo Credits. The sample ledger has 136 consumed, 24 reserved, and 840 available. Reserved credits are held separately from spendable credits. Transaction balances include funds still reserved for pending work. Model pricing and request usage use synthetic rates and UTC timestamps.
- Cloud history and trace-content consent start off and can change independently. The history service hides conversation titles and messages until the user opts in. Turning it off hides the preview records again. Trace placeholders show synthetic request metadata only.
- Conversation removal and secondary-session revocation require confirmation and change only the mounted fixture store. Account deletion is a confirmation rehearsal. It leaves the mock account and sessions intact.

Live Google Sign-In, authenticated APIs, production account changes, and trace detail belong to the later website integration phases.

## Environment Variables

See [`.env.example`](./.env.example). By default `NEXT_PUBLIC_DATA_MODE=mock` and no secrets or backend URLs are required.
