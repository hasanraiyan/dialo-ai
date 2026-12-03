# Dialo Cloud — Architecture and Implementation Plan

**Status:** Planned / pre-implementation  
**Baseline:** 3 December 2026  
**Repository:** hasanraiyan/dialo-ai — `backend/`

## 1. Product objective and scope

Provide managed access to hosted AI models for Dialo Android users who do not possess provider API keys. The Android app remains the personal agent runtime: conversation orchestration, local memory, tool discovery/execution, approvals, SIM call handling and personal files. The cloud is an inference gateway and account/control plane, not a remotely hosted personal agent.

- Cloud mode: Google sign-in directly inside Android, managed provider access and usage-based credits/limits.
- BYOK mode: existing direct provider access, without requiring a Dialo account or cloud subscription.
- Google sign-in is identity only, not authorization to read external Google account data.
- Preserve independent manual phone, local storage and BYOK functionality during cloud outages.
- Existing backend directory contains only a placeholder at the planning baseline. No implementation is implied by this document.

## 2. Architecture and responsibility boundaries

| Layer | Responsibility |
|---|---|
| Android | Chat/Voice agent orchestration, tools and approvals, local memory/profile/library, SIM call runtime, recordings and personal data; provider mode selection |
| Dialo Cloud | Authentication, model catalogue, provider routing/adapters, inference relay, metering, credits, limits, plans, payments, remote configuration, service monitoring |
| Model providers | Hosted text, image and realtime voice inference |
| Website | Discovery, onboarding, account and usage management |
| Admin dashboard | Model availability, pricing configuration, quotas, account/credit administration, operational monitoring |

Request flow: Android agent → selected provider mode → direct provider (BYOK) or authenticated Dialo gateway (Cloud) → model provider → streamed response/tool proposal → Android validates and executes permitted tools. Tool execution and personal-agent state never migrate to the cloud. Send only necessary context for inference; do not continuously upload personal data.

### Backend functional requirements

- Google identity verification, account lifecycle, secure session refresh/revocation and account deletion.

- OpenAI-compatible REST/SSE chat and image endpoints; preserve streaming, tool-call semantics and structured errors. Initially provide a Gemini Live-compatible secure WebSocket interface for realtime audio, interruption and session lifecycle.

- Separate Dialo REST control plane for account, model catalogue, wallet, usage, plans/payments and administration. Version and document contracts; expose model capabilities and availability rather than pretending providers are identical.

- Server-side provider credentials, provider adapters, per-model routing, quotas, rate limits, usage accounting and credit ledger. Handle failed/cancelled/partially streamed requests consistently; idempotent payment and credit operations.

- Admin role separation, auditable adjustments, remote model disablement, health and cost monitoring.

### Non-functional requirements

- TLS/WSS, secure secrets, tenant isolation, least privilege and redacted logs; never ship managed provider secrets to clients.

- Reliable cancellation, reconnect and timeout behavior; bounded retries; accurate error states for offline, exhausted credit and provider failure. Never silently switch modes or incur unexpected charges.

- Document latency, availability, cost and load targets before launch; test streaming and realtime performance on actual mobile networks.

- No cloud synchronization of personal memory, contacts, recordings or call history in current scope. Explicitly disclose necessary inference processing, retention and deletion policies. Preserve BYOK behavior even when Dialo Cloud is unavailable.

## 3. Google login and onboarding

Use Google sign-in for Dialo account authentication only, not access to Gmail, Drive or Google Calendar APIs. Offer a mode choice during onboarding; users selecting BYOK can skip login. Cloud users see available credits/model access, sign out safely and can return to BYOK. Authentication failures must not disable manual calling or existing local functionality.

Acceptance: a new user can authenticate and start a managed chat without supplying a provider key; BYOK user can configure a provider without signing in; sign-out revokes cloud sessions and does not silently delete local personal data. Cross-surface account identity is consistent for Android and website.

## 4. Proposed technology stack

| Component | Proposed technology |
|---|---|
| API and inference gateway | Python / FastAPI, async HTTP and WebSocket clients |
| Persistence | PostgreSQL, SQLAlchemy, Alembic |
| Authentication | Google identity token verification, short-lived Dialo access tokens and rotating/revocable refresh sessions |
| Streaming | SSE for chat; WSS for live audio |
| Distributed rate limits/session coordination | Redis only when justified by load or deployment topology |
| Deployment | Containerized service on Google Cloud Run (validate WebSocket timeouts and concurrency before committing) |
| Contracts | OpenAPI for HTTP; documented event schemas for SSE and WebSocket |
| Testing | Unit, integration, provider contract, end-to-end and load tests |

These are proposed choices, not irreversible decisions. Avoid introducing unnecessary microservices, queues or Redis before requirements justify them. Begin with a modular service with independently testable provider adapters.

## 5. Domain and service boundaries

| Module | Responsibility |
|---|---|
| Identity | Stable account ID keyed to verified Google issuer/subject, sessions, logout, account deletion |
| Catalog | Public model IDs, provider mapping, capabilities, availability, pricing version, limits |
| Providers | Server-side credentials and adapters; normalize errors, usage and cancellation |
| Gateway | Authenticate, authorize, validate, reserve budget, route inference, stream response and settle usage |
| Wallet | Immutable credit ledger, reservations, adjustments, reconciliations and available balance |
| Metering | Request/session IDs, provider/model, input/output/audio/image usage, status and applicable pricing snapshot |
| Administration | Role-protected catalog configuration, account limits, credit adjustments and audit history |
| Billing | Later payment checkout/webhooks, entitlements, refunds and reconciliation |
| Operations | Health/readiness, redacted telemetry, cost and abuse alerts |

Keep monetary amounts in integer minor units or exact decimal units, with explicit currency/credit conversion. Never use floating-point arithmetic for authoritative balances. Keep provider credentials outside database plaintext, application binaries and responses.

## 6. Proposed API contract

Paths are illustrative and subject to Android client contract review. Keep inference routes separate from account/admin routes.

| Interface | Purpose |
|---|---|
| POST /api/v1/auth/google | Verify Android Google identity token and issue Dialo session |
| POST /api/v1/auth/refresh | Rotate refresh session |
| POST /api/v1/auth/logout | Revoke session |
| GET /api/v1/me | Account identity and mode entitlements |
| DELETE /api/v1/me | Account deletion request |
| GET /v1/models | Available model catalog compatible with client expectations |
| POST /v1/chat/completions | OpenAI-compatible chat, streaming and tool-call results |
| POST /v1/images/generations | Supported image generation |
| POST /v1/images/edits | Supported image editing, bounded uploads |
| WSS live endpoint (path TBD) | Gemini Live-compatible bidirectional audio and event relay |
| GET /api/v1/wallet | Available and reserved credits |
| GET /api/v1/usage | Paginated usage and transaction history |
| Admin endpoints | Protected model, account, quota, credit adjustment and audit operations |
| Billing endpoints (later) | Checkout and verified payment webhooks |

Use consistent machine-readable errors for invalid input, unsupported model/capability, expired token, insufficient credit, rate limit, unavailable provider and timeout. Do not expose provider credentials or sensitive upstream error payloads. Define idempotency keys for mutations and billing operations. Validate compatibility against actual Android clients before freezing the contract; do not imply full OpenAI or Gemini protocol parity.

### Chat request lifecycle

1. Authenticate session and verify model entitlement, request size and rate limits.
2. Estimate maximum allowed spend and atomically reserve credit.
3. Route to configured upstream provider with server-side credentials.
4. Stream text and tool-call proposals without executing personal tools on the server.
5. Android validates and executes authorized tools locally; it sends only the required results as subsequent inference input.
6. Capture actual usage, settle reservation once and release unused credit. Handle disconnects and missing provider usage with a documented reconciliation policy.

### Realtime voice lifecycle

1. Authenticate WSS handshake; enforce per-user concurrency, model eligibility and session budget.
2. Open upstream live session; relay supported setup, audio, text, tool calls/results, interruption and termination events.
3. Enforce bounded frames, backpressure, idle and maximum session duration, and periodic budget checks.
4. Close both sockets on cancellation, exhaustion, disconnect or upstream failure. Reconcile usage exactly once. Do not blindly retry non-idempotent requests.
5. Test mobile network transitions, audio interruption, cancellation and provider-specific session resumption; document limitations rather than promising seamless reconnect.

### Credit integrity

- Reserve before upstream inference, settle using actual billable usage where available, release unused reservation.
- Make settlement and adjustments transactional and idempotent; concurrent requests must not overspend.
- Version prices and preserve the applied version for audit. Define policies for missing usage, canceled streams, provider failures and expired reservations.
- Never grant credits on an unverified client payment claim. Verify webhook signatures, event IDs, amounts and order references before posting ledger entries.
- Free allocation, pricing, plans, top-ups and refunds remain product decisions; no amounts are assumed.

## 7. Implementation roadmap

| Phase | Priority | Deliverables | Dependencies / acceptance gate |
|---|---|---|---|
| 1. Foundation | P0 | Project layout, config, database migrations, health, CI/test harness | Clean startup, migration and tests; secrets excluded from Git |
| 2. Identity | P0 | Google token validation, user identity, session refresh/revoke | Reject wrong issuer/audience/expired tokens; Android direct sign-in works; BYOK unaffected |
| 3. Catalog and adapters | P0 | Model capability catalog, provider credentials, adapter interfaces | Disable/reroute models safely; no provider key leakage |
| 4. Credit and quota foundation | P0 | Ledger, reservation, settlement, request limits | Concurrent spend and duplicate requests cannot corrupt balance |
| 5. Chat gateway | P0 | OpenAI-compatible chat/SSE and tool proposal transport | Streaming, cancellation, usage settlement and Android compatibility verified |
| 6. Live gateway | P0 | Gemini Live-compatible WSS relay | Audio and tool events, interruption, lifecycle and metering validated on physical Android devices |
| 7. Images and operational hardening | P1 | Supported image routes, size limits, health/metrics, rate limits | Image errors and usage accurate; load and failure tests pass |
| 8. Admin APIs | P1 | Model/user/credit/limit management with audit | RBAC, immutable audit history and tenant boundaries tested |
| 9. Android cloud mode | P1 | Mode selection, login, models, credits, chat/live integration | End-to-end user can use managed inference without provider keys; existing BYOK and SIM flows pass regression |
| 10. Billing and website | P2 | Payment integration when approved; website, user and admin dashboards | Signed webhook and duplicate protection; accurate account usage; no premature pricing commitments |
| 11. Release readiness | P0 release gate | Privacy, security, load/cost tests, deployment/rollback, support | Acceptance checklist complete and measurable targets agreed |

Credit and security foundations precede exposing paid upstream inference. Android contract validation begins in phase 1; integration is iterative, not postponed until the end. A native Android assistant track can proceed independently. No dates or owners are assigned until implementation estimates are available.

## 8. Website and dashboard requirements

Public site: explain the product, Cloud vs BYOK, supported device limitations, privacy boundaries, download/preregistration, documentation, support, terms and privacy policy. Avoid advertising unfinished features as released.

Authenticated user area (proposed): account, available models, balance, usage history, plans/payments when enabled, support and deletion. Android Google login must work without opening the website. Website authentication is separate from external Connected Apps.

Admin dashboard: separate access-controlled model/provider configuration, account limits, credit adjustments, payment state and aggregate reliability/cost metrics. Do not expose personal call recordings, chats, memory or files.

## 9. Security and non-functional requirements

- Validate all client tokens and provider response boundaries; enforce tenant isolation and least privilege. Use TLS/WSS, managed secret storage, key rotation and restricted admin roles.
- Redact tokens, personal prompts, audio, tool payloads and sensitive identifiers from logs. No continuous personal-data upload or automatic cloud memory sync.
- Apply request limits, concurrency budgets, payload bounds and abuse prevention before opening expensive provider sessions.
- Ensure bounded retries, timeouts, cancellation, backpressure and accurate error reporting; avoid silent fallback or unexpected charges.
- Account deletion and data retention policies must explicitly distinguish operational/billing records from inference content and Android-local files.
- Establish measurable latency, availability, error rate, concurrency, cost per session and recovery targets before release. Test under real mobile networks and provider outages.
- Maintain isolated SIM-call and personal-assistant runtimes; the gateway must not authorize or execute device actions.

## 10. Release acceptance checklist

- [ ] User signs in directly on Android with Google and starts managed chat and live voice without a provider key.
- [ ] BYOK works independently; manual dialing and existing local features remain functional without cloud access.
- [ ] Tokens and provider credentials remain protected; unauthorized cross-account access fails.
- [ ] Streaming chat, tool-call transport, live audio, interruption and cancellation pass Android contract tests.
- [ ] Every billable request has a traceable usage record and exactly-once ledger settlement; concurrent requests cannot overspend.
- [ ] Model disablement, insufficient credit, rate limits, offline network and upstream errors have clear UX and safe behavior.
- [ ] Admin access and credit adjustments are authorized and audited; website account balances match ledger.
- [ ] Privacy disclosures and retention policies match actual processing; no private call or memory synchronization.
- [ ] Load, failure, security and device regression testing pass; rollback and operational monitoring are documented.

## 11. Explicitly deferred

MCP, Connected Apps and external account OAuth scopes, wake words/always-listening microphone, on-device LLM inference, hosted personal-agent execution, cloud synchronization of private data, Windows companion dependency, and computer-use automation. Native Android app launching and Calendar Provider access are separate Android work, not cloud connector dependencies.

## 12. Decisions still open

| Decision | Required resolution |
|---|---|
| Hosting and database | Region, managed PostgreSQL, secret manager, Cloud Run suitability for long-lived live sessions |
| Providers and models | Initial catalog, provider contracts, exact supported streaming/tool/audio event semantics |
| Pricing | Free credits, conversion, margin, quotas, subscriptions/top-ups, refund rules |
| Session security | Token expiry, rotation, device/session revocation, recovery and deletion |
| Data protection | Provider retention, operational retention, disclosures and deletion obligations |
| Web scope | Launch vs preregistration, dashboard technology, payment timing |
| Release targets | Latency, uptime, peak concurrency, maximum session cost, device matrix |

## 13. Sources and maintenance

Consolidates the 1 December planning conversations **Check GitHub branches** and **MCP Integration Deferred**, the 2 December Product Roadmap, and the 3 December backend planning discussion. Related Android requirements are in [original issue #5](https://github.com/hasanraiyan/dialo/issues/5) and the [current repository](https://github.com/hasanraiyan/dialo-ai). The original issue is a historical reference, not evidence of current implementation. This document is a requirements baseline; proposed stack, endpoint paths and sequencing require validation. Update this document when decisions change. No implementation code is included.
