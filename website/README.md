# Dialo Cloud website

**Product status:** Dialo Cloud is deprecated due to high response latency and has no planned release. Android uses BYOK.

Next.js serves the public site, the account dashboard at `/dashboard`, and the operations console at `/admin`. The dashboards use the FastAPI API under `/api/v1`.

## Website configuration

Copy [`.env.example`](./.env.example) to `.env.local`. Use Node.js 24.15 or newer and the pnpm version from `package.json`.

| Variable | Value |
| --- | --- |
| `NEXT_PUBLIC_DATA_MODE` | `api` for live dashboards and production builds. |
| `NEXT_PUBLIC_API_BASE_URL` | Exact HTTPS API origin without a path or trailing slash. The production origin is `https://api.dialo.hasanraiyan.me`. |
| `NEXT_PUBLIC_GOOGLE_CLIENT_ID` | Google OAuth web client ID ending in `.apps.googleusercontent.com`. This identifier is public. |
| `NEXT_PUBLIC_APP_NAME` | Optional display name for the website configuration. |
| `DIALO_ENABLE_DASHBOARD_PREVIEW` | Set to `true` with `NEXT_PUBLIC_DATA_MODE=mock` for a local `next dev` fixture preview. |

Production builds, including deployment previews, require live configuration. Local mock mode exercises both dashboards, including an explicit synthetic consent state in admin trace details.

## Google Sign-In and local development

1. Create an OAuth client of type **Web application** in the Google Cloud project used for the Android identity integration, or in a dedicated integration project for testing. Add the exact website origin to the client's **Authorized JavaScript origins** and configure the consent screen and test users as needed. Google Identity Services uses a browser popup callback with a Dialo nonce.
2. Configure `DIALO_AUTH__GOOGLE_WEB_CLIENT_IDS` and `DIALO_AUTH__BROWSER_ORIGINS` as JSON lists with the client ID and exact website origin. Keep the existing Android audiences and client IDs configured separately. The backend maps both clients to the normalized Google issuer and subject. See the [backend auth configuration](../backend/docs/authentication.md) for JWT issuer, audience, Ed25519 signing key, and stable identity digest key.
3. Start disposable PostgreSQL and migrate it using the [backend setup instructions](../backend/README.md). Serve the backend and website over trusted HTTPS on the same site, for example two origins under a local development domain with trusted certificates and a local TLS proxy. Configure the website with the browser-reachable API origin. A generic cross-site Vercel preview cannot use the API's SameSite=Strict refresh cookie.
4. Run `pnpm install --frozen-lockfile` and `pnpm dev` from this directory. Open the HTTPS website at `/dashboard`. For admin checks, use a test account provisioned with the appropriate backend role.

The browser sends cookies only when FastAPI sets, rotates or clears the host-only refresh cookie. Web Locks coordinate refresh across tabs and access JWTs stay in memory. A lost rotation response requires signing in again. Keep backend signing keys, digest keys, and database credentials in backend-only untracked configuration. The website uses no Google client secret.

History and diagnostic consent are independent. Users can inspect their trace metadata and erase their own records. Operators use an account ID and reason to search or inspect trace metadata, and make a separate reasoned request for redacted diagnostic text. Verified usage and charged credits come from a matching settled request for the trace owner.

## Provider onboarding

In **Providers**, a Super Admin can add a disabled provider, enter its HTTPS API base and optional Gemini Live WSS endpoint, and add write-only credentials. The credential list shows a masked identifier, priority, state, cooldown and optional request quota. Use a new password entry to rotate a key. Revoke existing keys before changing a configured endpoint.

After testing the connection, use **Fetch models** to preview upstream models and choose which to import. Imports are unpublished drafts. In **Model catalogue**, open an imported draft by public model ID or add a model manually. Configure capabilities and limits, then publish a pricing version. Set spend caps under **Settings & flags** and enable the provider. A bounded chat test requires an audit reason and confirmation of the cost. Enable and publish the model to make it available in the user catalogue. Disabling it or its provider blocks new inference requests.

Under **Settings & flags**, a Super Admin can edit starter grants, spending caps
for actual providers, quotas, and retention. A blank provider cap denies spending.
Review conflicts before retrying and use the billing policy audit history to inspect
recorded changes. [Billing policy and rollout](../backend/docs/credits.md)

## Testing

From `website/`, run `pnpm lint`, `pnpm typecheck`, and `pnpm test`. For a production check, configure live mode and run `pnpm build`. Verify that a production build in mock mode fails.

The browser suite starts a production Next.js build and a loopback-only FastAPI test process against migrated disposable PostgreSQL. The test server uses signed test identity proofs through the normal backend Google verifier and an isolated provider transport for the onboarding scenario. The browser substitutes the Google button callback only in its test context.

1. Start the `postgres-test` Compose service in `backend/` with a generated disposable password. Export `DIALO_TEST_DATABASE_URL` for the loopback `dialo_test` database and `DIALO_E2E_PYTHON` pointing at the backend virtual environment's Python. Run backend Ruff, mypy, and `DIALO_REQUIRE_POSTGRES_TESTS=1 python -m pytest` in that environment. Run the suites sequentially because backend tests exercise migrations.
2. Generate temporary test TLS files and point `DIALO_E2E_CERT` and `DIALO_E2E_KEY` to their absolute paths. For example, run this in a temporary directory.

   ```bash
   openssl req -x509 -newkey rsa:2048 -nodes -days 1 \
     -subj /CN=app.dialo.localhost \
     -addext 'subjectAltName=DNS:app.dialo.localhost,DNS:api.dialo.localhost,IP:127.0.0.1' \
     -keyout key.pem -out cert.pem
   export DIALO_E2E_KEY="$PWD/key.pem" DIALO_E2E_CERT="$PWD/cert.pem"
   ```

3. Run the following from `website/`. To use an installed Chromium, set `DIALO_E2E_CHROMIUM` to its executable path.

   ```bash
   export NEXT_PUBLIC_DATA_MODE=api
   export NEXT_PUBLIC_API_BASE_URL=https://api.dialo.localhost:3444
   export NEXT_PUBLIC_GOOGLE_CLIENT_ID=dialo-web.apps.googleusercontent.com
   pnpm exec playwright install chromium
   pnpm build
   pnpm test:e2e
   ```

For a real Google smoke test, use the actual web client configuration and a dedicated account on trusted test HTTPS. Sign in with Google, check profile and wallet, reload in two tabs, revoke a secondary session, and sign out. Verify a native Android-channel login for the same Google account returns the same Dialo user ID, credit balance, and role. Use a disposable account for fresh-proof deletion. See the [authentication contract](../backend/docs/authentication.md) for the native exchange and release checks.
