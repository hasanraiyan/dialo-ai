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

## Phase 11D admin dashboard preview

The `/admin` route hierarchy is a local-only operator rehearsal: `/admin/users`, `/admin/providers`, `/admin/models`, `/admin/pricing`, `/admin/credits`, `/admin/usage`, `/admin/traces`, `/admin/settings`, and `/admin/audit`. It uses a separate typed `createMockAdminService()` store and deterministic fixtures under `components/admin/` and `lib/admin-mock.ts`. State is isolated to the mounted admin preview and resets on reload; it does not call an API or persist between tabs.

Admin and Super Admin labels, and the **Development mock role preview** selector, are presentation-only. They do not authenticate anyone or claim to implement authorization. Feature-flag controls are visibly Super Admin-only in the preview, disabled while the Admin mock role is selected, and also rejected by the mock service for that role. The production preview is fail-closed by the same `isDashboardPreviewEnabled` gate used by `/dashboard`; `/admin` never broadens the dashboard gate. Set `DIALO_ENABLE_DASHBOARD_PREVIEW=true` with `NEXT_PUBLIC_DATA_MODE=mock` in local development to preview either route.

All records are synthetic. Provider pages expose only non-secret reference labels (for example `provider.openai.api-key`), never keys, credential payloads or secret-manager access. Trace rows contain safe mock IDs, provider/model labels, outcome, duration, region and timestamp only; trace detail is deferred to Phase 11E. Real backend integration and authentication/authorization are deferred to Phase 11F.

Credit grants and deductions require a positive, bounded amount and a meaningful reason (at least 10 non-whitespace characters). The UI validates before showing an accessible confirmation; the service validates again and does not mutate state on invalid input. A confirmed adjustment changes only the selected mock account balance, local reconciliation history and local audit log. Provider changes, user suspension/reactivation, model/pricing edits, settings and feature-flag changes are likewise preview-only and confirmed where applicable. Preview data controls expose fixture, loading, empty and error states.

Use the existing commands above from `website/` to typecheck, lint, test and build the admin and user dashboards. Keep `/dashboard` behavior and its independent mock store intact.

## Environment Variables

See [`.env.example`](./.env.example). By default `NEXT_PUBLIC_DATA_MODE=mock` and no secrets or backend URLs are required.
