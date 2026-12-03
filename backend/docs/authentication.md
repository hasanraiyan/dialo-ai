# Dialo Cloud authentication

Phase 2 serves Google identity and Dialo device sessions under `/api/v1`. Android and the browser use the same account lookup. Android’s manual dialer, device tools and BYOK settings remain independent of Cloud authentication. The existing Android and website code have no live Dialo sign-in wiring. The backend contract is covered with mocked Google key retrieval and real PostgreSQL.

## Configuration

Use an untracked `.env` for local development and a secret source for the production API. `DIALO_AUTH` is mandatory for the production API. Local auth routes return `503` until configured. The migration CLI uses only the database settings and can run under a separate role without access to signing material.

| Variable | Purpose |
| --- | --- |
| `DIALO_AUTH__GOOGLE_ANDROID_AUDIENCES` | JSON list of the server OAuth client IDs passed to Android Credential Manager as `serverClientId`. |
| `DIALO_AUTH__GOOGLE_ANDROID_CLIENT_IDS` | JSON list of the registered Android OAuth client IDs accepted as alternate `azp` presenters. If Google supplies no `azp`, the approved server audience is sufficient. |
| `DIALO_AUTH__GOOGLE_WEB_CLIENT_IDS` | JSON list of the browser OAuth client IDs. A web token’s `azp`, if supplied, must equal its audience. |
| `DIALO_AUTH__BROWSER_ORIGINS` | JSON list of exact HTTPS website origins, without paths or trailing slashes. |
| `DIALO_AUTH__JWT_ISSUER`, `DIALO_AUTH__JWT_AUDIENCE` | Explicit Dialo issuer and API audience. Use a stable HTTPS issuer URL and distinct audience for each deployment. |
| `DIALO_AUTH__JWT_SIGNING_KEY` | Unencrypted Ed25519 PKCS#8 PEM held by the API. Provision the same key across its instances. |
| `DIALO_AUTH__IDENTITY_KEY` | Base64 encoding of a separate random 32-byte key. Keep it stable across instances and deployments. Rotation requires a planned identity digest migration. |
| `DIALO_AUTH__ACCESS_SECONDS` | Default `300`. Range `60`–`900`. |
| `DIALO_AUTH__REFRESH_DAYS` | Absolute family lifetime, default `30`. Range `1`–`90`. Rotation preserves this deadline. |
| `DIALO_AUTH__CHALLENGE_SECONDS` | Google proof lifetime, default `300`. Range `60`–`600`. |

To generate local keys, follow the Python 3.12 setup in the README. From `backend/`, fill in the commented OAuth client, origin, issuer, and audience values in `.env`. This command adds missing development keys to that untracked file without printing them.

```powershell
@'
from base64 import b64encode
from secrets import token_bytes
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, NoEncryption, PrivateFormat
from dotenv import dotenv_values, set_key

values = dotenv_values('.env')
if not values.get('DIALO_AUTH__JWT_SIGNING_KEY'):
    key = Ed25519PrivateKey.generate().private_bytes(Encoding.PEM, PrivateFormat.PKCS8, NoEncryption())
    set_key('.env', 'DIALO_AUTH__JWT_SIGNING_KEY', key.decode())
if not values.get('DIALO_AUTH__IDENTITY_KEY'):
    set_key('.env', 'DIALO_AUTH__IDENTITY_KEY', b64encode(token_bytes(32)).decode())
'@ | & $python -
```

## Identity, tokens, and lifecycle

- Google verification uses the published Google JWKS over HTTPS with bounded fetch time and size, cache freshness and refresh throttling. PyJWT verifies RS256 signatures, trusted issuer, intended audience, expiry, issued-at and applicable not-before. The proof must carry Dialo's signed nonce for the channel and action. A database uniqueness check consumes it once in the same transaction as the successful exchange.
- Both Google issuer spellings normalize to `https://accounts.google.com`. PostgreSQL uniquely indexes the normalized issuer and keyed subject digest. Email, display name, and HTTPS picture URL are bounded display fields. A new account always starts with role `user`. The registration hook runs in the same transaction as the account and first session. Its Phase 4 implementation must create the wallet and an idempotent grant keyed by the Dialo account UUID. Phase 2 supplies a no-op hook and exercises exactly-once invocation on concurrent registration plus rollback on failure.
- Dialo access JWTs are signed with EdDSA and an Ed25519 key and carry a dedicated `at+jwt` type, issuer, audience, user ID, session ID, `iat`, `nbf`, `exp`, and `jti`. Server authorization checks the current account and session in PostgreSQL on every protected request. Suspended or deleted accounts and expired or revoked sessions receive `401`. Role checks deny insufficient privileges with `403`; cross-account session targets receive the same `404` as missing targets. Routes can use `require_role(Role.ADMIN, Role.SUPER_ADMIN)` to explicitly permit those roles.
- Each device session is one family. Refresh credentials are random 256-bit values. PostgreSQL stores SHA-256 digests and retains used digests during the family lifetime. Rotation locks the owning account and family and spends the old digest before inserting a single successor. Presenting a used credential commits revocation of that family before returning `401`. Other families retain their own credentials. The same family deadline applies across rotations and bounds every access JWT.
- Clients should serialize refresh per family, including across browser tabs. If a response is lost after rotation may have happened, reauthenticate with Google to establish a new family. Retrying the previous value can revoke the family as a replay. A single-instance cache is used only for Google public keys. Revocation, account state, role checks and replay decisions read PostgreSQL.

## HTTP contract

All paths below are relative to `/api/v1`. Credential responses use `Cache-Control: no-store`. Errors use the Phase 1 envelope and echo `X-Request-ID`.

| Endpoint | Request and result |
| --- | --- |
| `POST /auth/challenge` | `{"client":"android"}` or `{"client":"web"}`. Returns `nonce` and `expires_in` for use in the Google sign-in request. |
| `POST /auth/google` | `client`, Google's `id_token`, and optional `device_label`. Returns Bearer `access_token`, `expires_in` and session UUID. Android also receives `refresh_token`. Browser refresh is set as a cookie. |
| `POST /auth/refresh` | Android sends `client` and `refresh_token` in JSON. Browser sends `{"client":"web"}` with the cookie. Both receive a new access JWT and rotated refresh credential through the original transport. |
| `GET /me` | Current profile with `Authorization: Bearer <access_token>`. Roles are `user`, `admin`, `super_admin`. |
| `GET /sessions` | Owned device sessions with `limit` (1–100) and `offset`. Expiry and revocation are expressed as timestamps. |
| `DELETE /sessions/{id}` | Revoke an owned device session. Repeated revocation of another owned session succeeds with `204`. The revoked current credential receives `401` on later use. |
| `POST /auth/logout` | Revoke the bearer token's session and clear the browser refresh cookie. A client with expired access can refresh once before calling logout. |
| `POST /auth/deletion-challenge` | Get a fresh Google nonce bound to the authenticated session and the deletion action. |
| `DELETE /me` | Send a fresh Google `id_token` for that nonce, with the current bearer token. Returns `204` after deletion and revocation commit. |

### Browser

Use the Google Identity Services callback to acquire an ID token with the nonce and send it to Dialo with `fetch`. Keep the access JWT in memory and send it explicitly in the Authorization header. Use `credentials: "include"` for requests that set, rotate, or clear the refresh cookie. Send `X-Dialo-CSRF: 1` on state-changing requests. Browsers supply the `Origin` header, which must match the configured allowlist exactly. Credentialed CORS applies only to approved origins and explicitly allowed methods and headers.

The API issues `__Host-dialo_refresh` with Secure, HttpOnly, SameSite=Strict, and a host-only `Path=/` as required by the `__Host-` prefix. Only the browser refresh endpoint reads this cookie as a credential. Use HTTPS and a same-site website and API so the cookie can travel. Cross-site preview deployments need an approved same-site setup. Keep both credentials out of URLs and persistent JavaScript storage.

### Android

Request a challenge directly from the API. Pass its nonce to Credential Manager's Google ID option and use the approved server OAuth client ID in `setServerClientId`. Send the resulting Google ID token to `/auth/google` with `client: "android"` and no browser Origin header. Keep the access JWT in memory and persist the opaque refresh credential encrypted with Android Keystore-backed storage, separate from BYOK provider keys. Replace the stored refresh token after each successful rotation. On revocation, suspension, replay or account deletion, clear Cloud credentials and return to the sign-in state. Cloud sign-in does not require the website. [Android Credential Manager sign-in](https://developer.android.com/identity/sign-in/credential-manager-siwg-implementation) · [Google ID token verification](https://developers.google.com/identity/sign-in/android/backend-auth)

### Deletion and retention

Deletion requires a fresh Google credential for the same account and a nonce minted specifically for deletion by the current session. This proves account control again through Google. The transaction marks the account deleted, clears its profile and device labels, revokes every session and removes their credential digests. The retained keyed identity tombstone prevents the deleted identity from signing in or registering again. A repeat request with revoked credentials receives `401` and does not rerun the deletion hook.

The transactional erasure hook is currently a no-op. Future history and trace erasure and legally required ledger retention belong there or in durable work scheduled in the same database transaction. External erasure, backup retention, and tombstone retention policy require release review. Cloud deletion leaves Android-local data under the user's device controls.

## Validation and release checks

Run the backend quality checks and pytest using the disposable PostgreSQL setup in the README. The tests generate test keys, mock Google's JWKS response, and exercise Google signature and claims, token substitution, concurrent registration and refresh, role changes, session ownership, browser CSRF, and deletion rollback across two app instances. PyJWT and cryptography perform signature operations, and HTTPX fetches Google public keys. [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect) · [PyJWT API](https://pyjwt.readthedocs.io/en/stable/api.html)

For a controlled real-token smoke test, create Android and web OAuth clients in a dedicated Google test project. Verify Android application package and signing fingerprints, add only the approved HTTPS test website origins, configure the backend with disposable PostgreSQL, and serve it over trusted test HTTPS. On a test device, drive Credential Manager with the returned nonce and configured server client ID. Exercise the exchange, `/me`, one refresh, and logout. Repeat with Google Identity Services on the test website to verify cookie and Origin behavior. Use a dedicated test account for deletion, obtain a fresh deletion nonce, and check a second session becomes unauthorized. Keep tokens out of terminal output and captures. Real Google tokens, a physical device and the deployed website require separate verification.

Before public launch, validate client IDs and signing-key custody, and set trusted-edge request rate limits for challenge, token verification and refresh endpoints. The backend bounds auth bodies and JWKS use. Distributed abuse limits, scheduled expired-session and replay-record pruning, signing-key rotation operations, and retention SLAs require later operational integration. A coordinated Ed25519 replacement invalidates outstanding access JWTs; active families can refresh against the new key.
