# Dialo Cloud — Final Product Requirements and Implementation Plan

**Decision baseline:** 3 December 2026 · All seven planning rounds confirmed  
**Repository:** [hasanraiyan/dialo-ai](https://github.com/hasanraiyan/dialo-ai) · `backend/`  
**Status:** Approved planning baseline; implementation and infrastructure validation pending.

This document supersedes the earlier proposed backend plan. Confirmed product decisions are requirements; specific API paths, schema fields, engineering mechanisms and phase ordering below are proposed implementation specifications unless expressly identified as confirmed. No implementation code is included.

## 1. Product goal and beta scope

Dialo is an AI-native Android dialer and personal assistant. Dialo Cloud provides managed external AI inference without requiring users to obtain API keys. It does not host the personal agent.

- **Cloud mode:** native Android Google Sign-In, managed model selection, one-time free credits, chat, live voice, image generation and editing. Open beta registration with limited credits.
- **BYOK mode:** users configure their existing external providers directly, without mandatory Dialo login, credits or cloud dependency. Preserve manual phone operation, local files, memory and existing call functionality.
- **Personal agent:** Android retains orchestration, tool discovery, approval and execution, memory, SIM call handling and local personal data. Cloud returns model outputs and tool proposals but never executes device tools.
- **Optional cloud history:** default local-only; explicitly opted-in Cloud conversations may be stored and viewed/deleted on the website. This supersedes the earlier blanket local-only conversation storage decision. No synchronization of private memory, contacts, call recordings or SIM transcripts; no cross-device conversation synchronization requirement.
- **Beta commercial model:** internally allocated Dialo Credits and usage tracking only. No payment gateway, checkout, paid top-ups, subscriptions, invoices or billing module in beta. Future business model is free credits plus paid top-ups.
- **Website:** public product pages, authenticated account dashboard and role-restricted administration. No web AI chat/playground initially.

## 2. Confirmed architecture and stack (Round 1)

| Component | Decision |
|---|---|
| Backend | Python FastAPI, modular monolith |
| Database | PostgreSQL on Supabase |
| ORM / migrations | SQLAlchemy 2.0 async / Alembic |
| Cache and distributed coordination | No Redis; PostgreSQL-backed coordination |
| Chat/image inference | OpenAI-compatible HTTP API, SSE for streaming chat |
| Live voice | Gemini Live-compatible secure WebSocket relay |
| Control plane | Versioned Dialo REST APIs |
| Model execution | External AI provider APIs only |
| Hosting | Google Cloud Run, single service |
| Website | Next.js + TypeScript, Vercel |
| Repository | Monorepo for Android, backend and website |

### Responsibility boundaries

| Layer | Owns |
|---|---|
| Android | Local agent, chat/voice UI, native assistant, tool registry, approvals, SIM call isolation, local memory, BYOK keys, cloud-mode preferences and authorized telemetry |
| Dialo Cloud | Identity, sessions, model catalogue, provider adapters, inference relay, wallet/credits, metering, rate limits, optional conversation history, tracing, remote flags, admin and operations |
| External providers | Hosted model inference; provider-specific data processing and billing |
| Supabase PostgreSQL | Durable application state, ledger, limits, session leases, trace/history storage |
| Website | Public information, user account management, admin interface; no inference UI in beta |

Flow: Android selects BYOK or Cloud. BYOK sends requests directly to the selected provider. Cloud sends authenticated inference requests to Dialo; gateway checks account/model/limits/credit, reserves budget, routes through a provider adapter, relays outputs, records usage and settles credits. Android executes authorized tool calls locally and submits necessary results to the model. Cloud never gains device permissions or executes tool proposals.

Use one deployable backend with clear module boundaries; no separate inference microservice, Redis, self-hosted model infrastructure or cloud agent orchestration. Shared limits, reservations and session state must remain correct across multiple Cloud Run instances. In-memory state is appropriate only for a currently connected stream and non-authoritative local caches.

### Proposed module organization

- Identity and authorization; provider/model catalogue; provider adapters; inference gateway; wallet and metering; quotas and leases; history and consent; tracing; administration and audit; feature flags; operations.
- Shared database/configuration/error handling and tests. Keep provider SDK details behind adapters. Keep admin endpoints separate from user endpoints. No payment module or payment tables during beta.
- Existing Android application is under `android-companion/`; backend under `backend/`; proposed website directory `website/` (confirm existing repository convention before scaffolding).

## 3. Authentication and account management (Round 2)

### Functional requirements

- Google Sign-In only; no email/password, OTP or alternate login. Native Android sign-in must not require the Dialo website. Website uses the same Google identity.
- Backend verifies Google identity token (signature, issuer, intended audience, expiry and applicable nonce). Explicitly allow configured Android/web client IDs; identify users by stable Google issuer/subject, not mutable email.
- Automatically create account on first valid login; initialize wallet and one-time starter grant atomically and idempotently. Profile contains Google ID, name, email and picture only; operational account metadata is separate.
- Own JWT authentication, not Supabase Auth or Firebase. Short-lived access tokens and rotating refresh tokens, independently revocable per device/session. Store refresh-token hashes, detect replay, revoke compromised session family, support logout/current session and session list/revocation. Store browser credentials securely (e.g., HttpOnly Secure cookies with CSRF protection where appropriate) and Android tokens in protected storage.
- Account statuses active, suspended, deleted. Suspension/revocation must prevent new inference and stop active sessions through bounded rechecks. BYOK/manual calling remains available.
- Roles User, Admin, Super Admin; enforce RBAC server-side for every protected operation. Suggested division: User owns own records; Admin manages authorized operational tasks; Super Admin manages roles and privileged security configuration. No self-escalation or client-trusted role claims.
- Self-service deletion from Android and website: reauthenticate for sensitive action, revoke sessions, erase personal history/profile/trace content, retain only legally necessary pseudonymized ledger records. Explicitly explain backup retention and that deleting cloud account does not silently erase Android-local data.
- Google authentication is identity only; do not request Gmail, Drive or external calendar permissions.

### Acceptance criteria

- [ ] First sign-in creates exactly one user and one initial grant even with retries/concurrency; same Google account resolves identically on Android and web.
- [ ] Invalid issuer/audience/signature/expiry and refresh replay fail; individual session revocation works across instances.
- [ ] BYOK works without account; cloud auth failure does not affect manual dialer or local data.
- [ ] Suspended users cannot start inference; role escalation and cross-account access are denied.
- [ ] Self-service account deletion and sign-out behave as documented.

## 4. AI provider and inference architecture (Round 3)

### Provider strategy

Primary providers: Google Gemini and OpenAI. Architecture must also support Superlinked SIE and other external providers through dedicated adapters. Exact additional models, endpoint compatibility, capabilities, pricing and integration timing require verification; do not imply every SIE model supports generative inference. Gemini Live is the initial managed realtime provider; OpenAI Realtime is not required in beta.

- Dynamic database-backed provider/model catalogue. Admin creates, edits, enables/disables models, capabilities and prices; model selection is manual.
- Catalogue includes stable Dialo model ID, upstream model ID, provider, display name, capabilities, request limits, availability, applicable pricing and billing units. Separate public metadata from privileged provider configuration.
- Store provider credentials as AES-256-GCM ciphertext in a private PostgreSQL schema; the database never contains provider-key plaintext. The Super Admin onboards write-only keys, and runtime access binds authenticated data to the credential and value version. The transport validates provider endpoint addresses and connects with the configured TLS hostname. In-memory secrets are confined to isolated test fixtures.
- Dedicated adapters normalize supported requests, streaming events, usage, errors and cancellation. Do not pretend providers have identical features. Validate requested capability before upstream call. Unsupported parameters produce explicit errors.
- No automatic or silent provider/model fallback. User chooses retry or another model. Retries are bounded and must not duplicate billable operations.
- Access restricted to authenticated first-party Android and website clients (website management only in beta); no user-generated third-party Dialo API keys. A public mobile client cannot be proven first-party merely from a header; enforce valid sessions, authorization, quotas and abuse controls.
- User can inspect model name, provider, capabilities and pricing. Never expose upstream credentials.

### Chat, images and live voice

**Chat:** OpenAI-compatible completions, streaming SSE and non-streaming responses, supported multimodal input, tool-call transport and structured errors. Preserve valid incremental tool-call IDs/arguments. Android executes tools, never the gateway.

**Images:** generation and editing for enabled models; enforce supported formats, byte/dimension limits, request authorization and provider-specific billing. Transiently process inputs/outputs; do not automatically store attachments or generated images in cloud history. Explicit history attachment support would need separate requirements.

**Live:** relay the supported native Gemini Live bidirectional protocol using WSS. Authenticate before upstream session creation. Support setup, audio/text events, tool proposals/results, interruption, usage, cancellation and close/error events. Validate event types and limits, use bounded buffers/backpressure, track idle/absolute session deadlines, and close both endpoints on exhaustion/revocation/disconnect. Do not blindly replay audio or non-idempotent requests on reconnect. Session resumption depends on provider support. Max live duration configurable within upstream and Cloud Run limits.

**Request lifecycle:** authorize → validate account/model/capabilities/size/limits → reserve credit and provider spend budget → invoke adapter → relay response → capture verified usage → finalize settlement exactly once logically → release unused reservations/leases. Handle failure and uncertainty explicitly; no long database transaction while streaming.

### Acceptance criteria

- [ ] Gemini and OpenAI adapters pass mocked contracts and controlled real-provider smoke tests; adding another provider does not require redesigning the gateway.
- [ ] Model disablement, unsupported capability, malformed input, insufficient credit and upstream outage fail predictably before or during inference as applicable.
- [ ] Android chat/voice flows preserve streaming, tool events, audio interruptions and cancellation.
- [ ] No cloud execution of local tools; no upstream API key in clients, responses, logs or catalogue.

## 5. Credits, pricing and usage (Round 4)

**Beta scope is credit accounting, not customer billing.** Future payments are deferred entirely.

| Requirement | Confirmed policy |
|---|---|
| Unit | Dialo Credits, internal virtual currency |
| Registration grant | One-time, amount admin-configurable |
| Pricing | Provider cost + configurable markup per model/usage type |
| Metering | Actual verified provider-reported billable usage |
| Live | Actual audio/text tokens and provider billing units |
| Images | Model-specific tokens/images/resolution billing units |
| Exhaustion | Reject new inference and safely terminate active sessions when budget exhausted |
| Expiry | Purchased credits never expire (future); promotional expiration configurable |
| Admin | Grant/deduct credits with reason and audit history |
| Promotions | Admin grants initially; promo codes later |
| Dashboard | Per-request provider/model, usage, cost and transaction history |
| Failures | Charge only verified billable usage; reconcile uncertain cases |
| Payments | No provider, interface, top-ups or billing implementation during beta |

### Accounting specification

- Use exact decimal or fixed integer subunits for credits and provider cost; no binary floating-point balances. Set conversion/rounding rules before rollout. Version prices by model and usage category; snapshot the effective price and markup at request/session start.
- Wallet is backed by immutable ledger entries, including registration/admin grant, usage debit, adjustment, expiry and correction. Maintain explicit available/reserved values; expired grant buckets and allocation rules must be defined and tested. No silent mutation of ledger history.
- Atomically reserve a bounded maximum cost before inference, using PostgreSQL transactions/row locks or equivalent conditional updates. For live sessions reserve/increment budget in bounded chunks, stop upstream consumption safely before budget limit, and account for in-flight work.
- Finalization must be idempotent using unique request/session/settlement identifiers. Settle verified actual usage once, release unused reservation and prevent duplicate deductions on retries or process death.
- Unknown provider usage is pending reconciliation, not a fabricated charge. Persist enough non-content metadata for reconciliation, bound hold duration and define administrative correction workflow. Recover stale leases/reservations on restart or scheduled maintenance; do not release a reservation while its request may still incur costs.
- Concurrent requests must not authorize spending beyond available balance; if provider overrun is unavoidable, record it separately and resolve via explicit policy, never create an unapproved negative user balance. Admin deductions must respect active reservations or cancel/resolve them first.
- Maintain provider cost records and independent global/provider spend caps; caps must coordinate across instances and fail closed when exhausted. Budget alerts supplement but do not replace enforced application caps.
- User sees credit balance, reservations, dated usage and credit transaction history; provider cost and internal margin visibility can be restricted to admin while showing the user's credit charge.

### Acceptance criteria

- [ ] Concurrent grants/reservations/settlements preserve ledger invariants; no duplicate starter grant or double charge.
- [ ] Price version changes do not alter historical charges; verified failures/partial streams settle according to policy.
- [ ] Zero balance blocks new requests; live exhaustion closes session safely.
- [ ] Every admin adjustment records actor, reason, amount, target and timestamp.
- [ ] No checkout, payment webhook, invoice, order, subscription or real-money collection feature exists in beta.

## 6. Database, privacy and security (Round 5)

Confirmed: Supabase PostgreSQL, SQLAlchemy 2.0 async, Alembic, UUID v7 primary identifiers, PostgreSQL distributed rate limiting, admin-configurable per-user/model/request limits, initially one concurrent live session per user, local + production environments, daily backups with point-in-time recovery, Google Cloud Logging/Monitoring.

### Proposed logical data model

| Entity | Purpose and critical constraints |
|---|---|
| users | Unique Google issuer/subject; account status, role, profile |
| user_sessions | User/device session, hashed refresh credentials, expiry/revocation |
| providers | Adapter type, enabled status, approved secret reference, spend policy |
| models | Unique public model ID, upstream ID, provider, capabilities, limits |
| model_pricing | Immutable effective pricing versions and units |
| wallets | User balance projection, reserved amount; transactional consistency |
| credit_transactions | Immutable grant/debit/adjustment/expiry/correction, unique operation IDs |
| credit_reservations | Request/session hold, lease state, expiry and settlement |
| inference_usage | User/model/request, verified usage units, price snapshot, cost, status |
| live_sessions | Cross-instance live-session lease, heartbeat/expiry, revocation state |
| rate_limits | Atomic distributed counters/windows for configured scopes |
| spending_budgets | Provider/global reservations and spend tracking |
| conversation_preferences | Opt-in consent state/version and history retention |
| conversations / messages | Opted-in personal Cloud chat/voice text only; ownership and deletion |
| trace_preferences | Metadata/content tracing choices and consent |
| traces / spans | Trace tree, sanitized metadata, timings, optional protected content |
| feature_flags / system_settings | Typed configuration, version and audit reference |
| audit_logs | Actor, action, target, reason, timestamps, sanitized change record |

Logical schema is proposed, not finalized DDL. Use foreign keys, unique constraints, bounded field sizes, indexes on ownership/time/status, explicit UTC timestamps and transactional invariants. No payment tables. UUID v7 generation method must be compatible with selected runtime/database version.

### Database operations

Use encrypted PostgreSQL connectivity with certificate verification and least-privilege database roles. Choose direct/session/transaction pool connection mode based on Cloud Run networking, async driver and prepared-statement compatibility. Size SQLAlchemy pools and overflow so maximum instances plus migration jobs do not exhaust Supabase connection limits. Do not expose database service credentials to clients; backend enforces tenant authorization and may add database policies as defense in depth. Configure query/lock timeouts, bounded transactions and migrations. Automated daily backup/PITR capability and cost must be verified on selected Supabase plan; test restoration before launch.

### Privacy and data classes

| Data | Policy |
|---|---|
| Account/profile/session | Minimum necessary identity and security metadata |
| Inference context | Transient by default; no routine content logging |
| Optional cloud history | Explicit opt-in, owner-scoped view/delete, no automatic retroactive upload |
| Trace metadata | Enabled by default with clear disclosure; sanitized, bounded and retention-controlled |
| Trace content | Separate explicit opt-in, redaction, restricted diagnostic access, revocable and deletable |
| SIM call recordings/transcripts, contacts, memory/files | Remain local; no cloud history or telemetry upload of these data by default; exclude from content tracing |
| Ledger/usage | Retain necessary ledger records; configurable operational retention; pseudonymize retained records after deletion |
| Logs | Structured operational metadata only, never prompts, responses, audio, access/refresh tokens or secrets |

History opt-in and sensitive trace opt-in are independent, disabled by default for content. Disabling stops future collection; offer deletion of existing stored content. Store only authorized conversation text with necessary metadata, not raw call audio or private files; history records are never a source of implicit agent memory. Cloud history and trace metadata/content default to 30-day retention, configurable from 1 to 3650 days. Confirm backup deletion lag and provider processing/retention disclosures before release.

### Security controls

TLS/WSS, restrictive CORS, CSRF protection for cookie-authenticated operations, validated JWT and server-side RBAC, input validation, bounded payloads, least-privilege PostgreSQL roles, authenticated encryption, audit logging, safe error responses. Never trust model output or client trace fields to authorize actions or charges. Rate limits use PostgreSQL atomic coordination across instances; expired counter cleanup and contention/load tests required. Enforce concurrency through leases, not instance-local counters. Structured logs must scrub sensitive URL/query/header fields and provider exceptions. Apply retention and deletion to history/trace data, backups and exports. Security tests cover IDOR, auth replay, injection, SSRF, privilege escalation and denial-of-wallet attacks.

## 7. Dialo Tracing — LangSmith-style observability (Rounds 5–6)

Build native observability within Dialo, not a dependency on LangSmith. The full agent is on Android, so instrument both Android and cloud and correlate spans using trace/run/span IDs and parent IDs. Backend-only traces cannot represent local tool timings.

- Trace hierarchy: agent run → model request(s), auth/quota/reservation/provider spans, local tool discovery/approval/execution spans, response and settlement; record status, start/end/duration, provider/model, verified usage/cost and sanitized error categories.
- Propagate correlation IDs across successive inference requests and submit bounded authenticated Android telemetry batches; deduplicate spans, allow out-of-order arrival and clock-skew handling. Client timing is diagnostic and never authoritative for billing, security or tool execution.
- Waterfall timeline, nested expandable span tree, run summary, durations, tokens/units, cost and errors. Filter by time, model, provider, status and permitted user scope. Mark missing/partial spans honestly.
- Metadata tracing enabled by default; sensitive input/output inspection requires separate opt-in and explicit authorization. Redact secrets, OTPs, credentials and private data at source and server; exclude isolated SIM content. Enforce field/size limits, configurable sampling/retention and independent deletion.
- User can view own traces; admins can access authorized diagnostic traces only, with least-privilege access and audit trail for sensitive inspections. Do not turn the admin console into unrestricted conversation browsing.
- Keep trace content separate from Cloud history and Google Cloud operational logs. No raw audio recording for tracing. Tracing failures must not prevent inference or corrupt credit accounting.

**Acceptance:** correlated mock Android/cloud trace displays correct nesting and timing; missing data is marked; user A cannot access user B traces; admin sensitive access requires authorization and is audited; disabling content tracing prevents subsequent capture; deletion and retention work; no secrets or SIM content in telemetry.

## 8. Proposed HTTP and WebSocket contracts

Version Dialo control plane under `/api/v1`; preserve provider-compatible inference paths. Exact path names and event schemas are engineering proposals pending Android/provider contract tests.

| Endpoint | Purpose |
|---|---|
| POST /api/v1/auth/google | Verify Google identity and establish Dialo session |
| POST /api/v1/auth/refresh | Rotate refresh credential |
| POST /api/v1/auth/logout | Revoke current session |
| GET /api/v1/me | Own identity, role, status and entitlements |
| DELETE /api/v1/me | Self-service account deletion |
| GET /api/v1/sessions | Own active/revocable sessions |
| DELETE /api/v1/sessions/{id} | Revoke owned session |
| GET /v1/models | Enabled model catalogue in compatible form |
| GET /api/v1/models | Extended catalogue, capabilities and credit pricing |
| POST /v1/chat/completions | Chat, SSE/non-streaming, tool proposals |
| POST /v1/images/generations | Supported image generation |
| POST /v1/images/edits | Supported image edits |
| WSS /v1/live (proposed) | Gemini Live protocol relay; authenticated handshake |
| GET /api/v1/wallet | Available/reserved credits |
| GET /api/v1/usage | Own paginated usage |
| GET /api/v1/credit-transactions | Own ledger history |
| GET/PATCH /api/v1/preferences | History/trace consent and preferences |
| GET/POST /api/v1/conversations | List/store opted-in personal conversation history |
| GET/DELETE /api/v1/conversations/{id} | View/delete owned conversation |
| POST /api/v1/traces/ingest | Bounded authenticated Android trace ingestion |
| GET /api/v1/traces | Own trace summaries |
| GET/DELETE /api/v1/traces/{id} | Own detail/deletion as permitted by retention policy |
| GET /api/v1/config | Authorized feature flags and runtime limits |
| /api/v1/admin/* | Role-restricted users/providers/models/prices/credits/usage/traces/settings/audit |
| GET /healthz, /readyz | Minimal health/readiness; no secret diagnostics |

No billing endpoints in beta. Define request IDs, idempotency semantics, pagination, structured error envelope and provider-compatible errors. HTTP/SSE/WS contracts distinguish invalid/expired auth, permission, unsupported capability, insufficient credits, rate limit, provider failure and timeout. For browser auth define cookie/CSRF and cross-origin strategy; for WSS avoid long-lived credentials in logged URLs. Never represent successful upstream connection as successful inference. Document streaming terminal events, cancellation, missing usage and reconciliation.

## 9. Website, user dashboard and admin panel (Round 6)

Confirmed: Next.js + TypeScript, Tailwind CSS + shadcn/ui, single frontend on Vercel with public/user/admin routes, light/dark/system themes, no analytics initially.

Domains: `https://dialo.hasanraiyan.me` (website), `https://api.dialo.hasanraiyan.me` (Cloud Run API). DNS/TLS mapping mechanism and ownership verification are deployment tasks.

### Public website

Landing page, features, download/preregistration appropriate to availability, documentation, privacy policy, terms and support. Clearly explain Cloud vs BYOK, device limitations, managed inference, opt-in history and tracing, credit beta and no current paid plans. Do not advertise unshipped capabilities as available.

### User dashboard

Overview, available/reserved credits, model catalogue with pricing/capabilities, per-request usage, transaction history, opted-in conversation history view/delete, own trace viewer, profile, session management and account deletion. Same Google identity as Android. No web AI chat, payment interface, cloud history synchronization or admin role escalation.

### Admin dashboard

| Section | Required capability |
|---|---|
| Overview | Aggregate users, usage, provider cost, errors, health and credit trends |
| Users | Search/status, suspend/reactivate, permitted account actions; role changes Super Admin |
| Providers | Configure provider instances, endpoints and managed keys, then enable or disable |
| Models | Create/edit/enable/disable model, capabilities and limits |
| Pricing | Manage versioned model/unit prices and markup |
| Credits | Grant/deduct with mandatory reason, inspect ledger and reconciliation |
| Usage | Filter provider/model/request/status, inspect verified metering and spending |
| Traces | Authorized waterfall/tree, timing, errors, usage, opt-in input/output inspection |
| Settings | Starter grant, limits, retention, spending caps, live duration, feature flags |
| Audit | Immutable actor/action/target/reason/time history |

Enforce backend permissions independent of client route visibility; sensitive actions require confirmation, validation and audit. No raw provider keys, payments module or unrestricted personal content access. Feature flags are server-controlled, typed, versioned, audited and checked by relevant backend and Android paths; no remote code execution.

**Acceptance:** public navigation/download/support works; users see only own accurate data; role-restricted routes/API calls deny unauthorized access; admin changes are applied/audited; trace viewer supports nesting and authorized content; history deletion is effective; themes and responsive layouts tested.

## 10. Deployment, CI/CD and release (Round 7)

| Setting | Confirmed value |
|---|---|
| Cloud Run region | Mumbai, asia-south1 |
| Minimum instances | 0 |
| Maximum instances | 3 initially |
| Container | 1 vCPU, 1 GiB RAM initially |
| Services | One service for REST, SSE, WSS |
| Live session duration | Admin-configurable within infrastructure/provider limits |
| Backend CI/CD | GitHub Actions; automatically deploy main after passing tests |
| Website CI/CD | Vercel Git integration and preview deployments |
| Registry | Google Artifact Registry |
| Infrastructure | Cloud Console and documented deployment commands; no Terraform/Pulumi requirement |
| Migrations | Dedicated migration job before production rollout |
| Tests | Unit, integration, API contract, E2E; mocked providers in CI, controlled real smoke tests |
| Quality | Ruff, mypy, pytest |
| Beta | Open registration with limited one-time free credits |
| Capacity target | 100 registered users, 10 concurrent inference sessions |
| Availability | Best effort, no formal SLA |
| Spending | Enforced provider spending caps + Google Cloud budget alerts |
| Rollback | Cloud Run revision rollback, backward-compatible database migrations |
| Notifications | Email for critical errors/outages/spend thresholds |
| Workflow | GitHub milestone, individual issues, feature branches |
| Approach | Backend foundation first, incremental Android and website integration |

### Production infrastructure

Containerized FastAPI service, separately provisioned provider encryption keys, Artifact Registry, Supabase PostgreSQL and Google Cloud Logging/Monitoring. Configure Cloud Run request timeout, concurrency, health/startup behavior, memory and database pool within limits; verify current Cloud Run WSS/request lifetime constraints and region/domain mapping support before deployment. A single WebSocket consumes concurrency for its lifetime; min zero creates cold-start tradeoffs. Do not promise 10 concurrent sessions until load tests validate combined chat/live/HTTP traffic and database pools. Configure upstream connect/read deadlines and graceful shutdown; sessions interrupted by rollout/revision change must reconcile safely.

No Redis. Use PostgreSQL shared counters/leases and durable reconciliation. A periodic maintenance mechanism is required for stale reservations, sessions and retention even when service scales to zero; choose a scheduled Cloud Run Job or authenticated scheduler trigger after validating costs and operational constraints.

### CI/CD and migration gates

Feature branch → GitHub issue-linked review → CI lint/type/unit/integration/contract tests → merge main → serialized production workflow → build immutable image tagged with commit SHA → push Artifact Registry → dedicated Alembic migration job (success required) → deploy Cloud Run revision → readiness/smoke validation → monitor and rollback when needed. Use least-privilege GitHub Actions OIDC/Workload Identity Federation rather than long-lived service account keys; protect production credentials and workflow configuration. Separate backend and website path triggers; Vercel previews must not accidentally mutate production data or expose prod secrets. Since no staging environment is required, use isolated local/CI databases and preview-safe configuration. Keep migrations expand/contract compatible with old/new revisions; never automatically downgrade destructive schema on rollback. Backup and restore procedures documented and tested.

### Monitoring and spending

Track availability, latency/first-token time, live setup failures, active streams, connection counts, queue/lock contention, usage reconciliation backlog, provider errors/cost and resource saturation. Alert via email for critical errors/outages and spending thresholds. Budget alerts are not hard spend limits; enforce application caps with atomic reservation and verified settlement. Document incident triage, provider disablement, rollback and user communication procedures. Exact thresholds/recipients require configuration before launch.

## 11. Implementation priorities and dependencies

Use a Dialo Cloud milestone, issue per bounded workstream, feature branches and review. No actual issue creation or code changes are implied by this planning update.

| Phase | Priority | Deliverables | Dependency / exit gate |
|---|---|---|---|
| 1 Foundation | P0 | FastAPI modules, async DB, Alembic, config, Docker, health, quality tools and CI | Local setup/migrations/tests reproducible; secrets excluded |
| 2 Identity | P0 | Google verification, JWT, sessions, RBAC, accounts and deletion skeleton | Phase 1; native login contract and auth regression verified |
| 3 Catalogue | P0 | Providers, adapters, dynamic models/capabilities, secret references, pricing versions | 1–2; adapter contracts and authorized catalogue |
| 4 Credits/quotas | P0 | Starter grants, ledger, reservations, usage, reconciliation, rate limits and spend caps | 2–3; transactional concurrency/idempotency tests |
| 5 Chat gateway | P0 | OpenAI-compatible chat/SSE, tool transport, metering | 3–4; streamed/canceled/error contract tests |
| 6 Live gateway | P0 | Gemini Live relay, session leases, budget checks, interruption/recovery | 3–5; mobile-device/live load tests |
| 7 Image gateway | P0 beta | Image generation/edit, payload controls and usage | 3–4; capabilities/cost/error tests |
| 8 History/tracing | P1 beta | Opt-in history and deletion, consent, trace ingestion, spans, retention | 2,5–7; privacy/isolation and trace correlation tests; instrument gateway earlier |
| 9 Admin/control | P1 beta | Operational RBAC APIs, model/pricing/credit controls, audit, flags | 2–4,8; authorized configuration and audit verified |
| 10 Android integration | P1 beta | Cloud mode, native login, model/credit UI, inference, history/trace consent and telemetry | Incremental after 2; end-to-end Cloud/BYOK/SIM regression |
| 11 Website | P1 beta | Next.js public site, user/admin dashboards and waterfall | Incremental after 2–4; ownership/RBAC and responsive UX |
| 12 Deployment/release | P0 gate | Cloud Run, Vercel, migration job, backups, alerts, caps, load and security tests | All beta requirements; release checklist complete |

Build deployment/CI foundations early; production promotion only after applicable gates. Android contract validation begins in phase 1 and continues incrementally. Native Android overlay, app-opening and other device integrations remain separate from Cloud and are not dependent on it. No dates or owners assigned.

## 12. Cross-cutting acceptance and release checklist

- [ ] Google-only native Android login and website identity work; session rotation/revocation, suspension, role isolation and deletion tested.
- [ ] Open registration creates a single configurable free grant; no payment implementation.
- [ ] Gemini/OpenAI chat and enabled image capabilities work; Gemini Live works end-to-end; adapters extensible to verified additional providers.
- [ ] Model selection, capability validation, manual fallback, errors and no credential disclosure verified.
- [ ] Actual metering, versioned pricing, concurrent reservations, reconciliation and idempotent settlement pass failure/restart tests.
- [ ] PostgreSQL distributed rate limits, per-user live concurrency and global/provider caps work across at least two instances.
- [ ] BYOK, local memory/tools, manual dialer and SIM call isolation unaffected; no cloud tool execution.
- [ ] History default off; opt-in owner-scoped view/delete works; no SIM recordings/private memory synchronization.
- [ ] Metadata trace waterfall combines Android and backend spans; content requires separate consent; access audited and retention/delete tested.
- [ ] User dashboard and admin controls enforce server-side RBAC and accurate state; no web chat or billing.
- [ ] CI passes Ruff, mypy, pytest and integration/contract/E2E suites; real-provider smoke tests controlled for spend.
- [ ] Cloud Run Mumbai initial configuration, Vercel domains, migration job, secret IAM and rollback verified.
- [ ] Daily backup/PITR available on selected Supabase plan and restoration tested.
- [ ] Load tests validate 100-user / 10-concurrent-session target, including mixed live/chat traffic, scale-out, disconnects and cold starts.
- [ ] Email incident/spend alerts configured; privacy/terms/support reflect actual features and provider retention; best-effort beta clearly communicated.

## 13. Explicitly deferred / excluded

- Real-money billing, payment gateway, paid top-ups, subscriptions, checkout, invoices, orders, payment webhooks, promo codes; future free-plus-paid-top-up business model retained.
- MCP, external Connected Apps and external-account OAuth scopes (Google Sign-In identity and native Android Calendar Provider are distinct).
- Wake words, always-listening microphone, on-device LLMs, self-hosted cloud models, cloud-hosted personal agent, computer-use automation.
- Cloud sync of private memory, contacts, recordings or SIM transcripts; general multi-device conversation sync.
- Web AI chat, OpenAI Realtime as managed live provider initially, third-party API key access, Redis, Windows companion dependency.
- No claim that additional SIE models, native features or any infrastructure are already verified or deployed.

## 14. Remaining engineering parameters — not unresolved product choices

All seven questionnaire rounds are confirmed. The following values require technical validation/configuration rather than reopening the agreed architecture.

| Parameter | Required follow-up |
|---|---|
| Supabase plan/region/network | Verify PITR cost/availability, database region/latency, connection mode, SSL and pool budget |
| Google identity | Android signing fingerprints/client IDs, web client IDs, nonce/token lifetimes, refresh rotation settings |
| Model catalogue | Exact model IDs, SIE/other API capability and commercial verification, protocol compatibility |
| Credits | Starter amount, conversion/precision/rounding, markup values, grant expiry allocation, uncertain usage/overrun reconciliation |
| Limits | Per-model/user request limits, global caps, lease timeouts, live duration and payload sizes |
| Data | History/trace/operational retention periods, consent copy, provider retention, legal ledger retention and backup deletion lag |
| Observability | Sampling, span limits, diagnostic-access policy, alert thresholds and recipients |
| Infrastructure | Domain/TLS routing, Cloud Run timeout/concurrency, maintenance scheduler, Supabase pool limits, load-tested CPU/RAM |
| Release | Latency and error-rate targets, device matrix, support procedures and rollback smoke checks |

## 15. Source register and maintenance

Consolidated from the 1 December discussions **Check GitHub branches** and **MCP Integration Deferred**, the 2 December [Product Roadmap](https://chatgpt.com/space/page_693b0dd6bcd88191a351830fe0a38164), initial backend plan and all seven confirmed decision rounds on 3 December 2026. [Original Android issue #5](https://github.com/hasanraiyan/dialo/issues/5) is historical context; validate current monorepo code before native changes. This file is the backend planning source of truth; earlier roadmap assumptions about Redis, payment scope, local-only conversation history and deployment have been superseded where inconsistent. Maintain it as decisions change. No implementation code or infrastructure deployment was performed by this documentation update.
