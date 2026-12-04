# Admin control plane

Run `python -m alembic upgrade head` before deploying the API. Revision `0011_persist_billing_policy` seeds missing runtime settings conservatively and preserves saved values. Coordinate application and schema versions during rollout or rollback. [Billing rollout](credits.md#migration-and-rollout) · [Provider migration and recovery](catalogue.md#migration-and-recovery)

All endpoints use an access token in `Authorization: Bearer <token>`. The API checks the role and account status in PostgreSQL. Browser mutations also require the approved `Origin` and `X-Dialo-CSRF: 1` header. Sensitive requests take a trimmed, nonblank `reason` of up to 500 characters. Collection endpoints accept `limit` and `offset` unless specified by their schema. The local OpenAPI document at `/openapi.json` describes the complete request and response types. Responses containing administrative or client configuration data use `Cache-Control: no-store`.

## Operations

Paths below are relative to `/api/v1/admin`. Super Admins have the Admin permissions as well.

| Method and path | Role | Contract |
|---|---|---|
| GET `/overview` | Admin | User counts by status, request counts by state, verified provider cost, and balances and net credit activity |
| GET `/users` | Admin | Filter by `status` or search by email, display name, or UUID with `q` |
| PATCH `/users/{user_id}/status` | Admin | `{suspended, reason}`. Suspension revokes all sessions. A reactivated user signs in again |
| PATCH `/users/{user_id}/role` | Super Admin | `{role, reason}` with `user`, `admin`, or `super_admin` |
| GET `/providers` | Admin | Provider IDs, adapters, names, and availability |
| GET, PUT `/providers/{provider_id}` | GET Admin, PUT Super Admin | Read provider configuration or save `{config, reason}`. New providers start disabled |
| GET, POST `/providers/{provider_id}/credentials` | Super Admin | List masked credential metadata or add a write-only key with `{label, key, priority, enabled, reason}` and an optional `requests_per_minute` |
| PATCH, DELETE `/providers/{provider_id}/credentials/{credential_id}` | Super Admin | Edit metadata, enable or disable, or revoke with an audit reason |
| POST `/providers/{provider_id}/credentials/{credential_id}/rotate` | Super Admin | Rotate with `{key, reason}` |
| POST `/providers/{provider_id}/test-connection`, `/providers/{provider_id}/discover` | Admin | Probe or preview upstream models. Discovery accepts `{cursor?, limit?}` |
| POST `/providers/{provider_id}/import` | Admin | Import selected model IDs, upstream IDs and display names as unpublished drafts |
| POST `/models/{model_id}/test` | Admin | Run bounded chat against a priced model with `{authorize_cost: true, prompt, max_output_tokens, reason}` |
| GET `/models`, GET `/models/{model_id}` | Admin | Catalogue with disabled models, capabilities, limits, and provider identifiers |
| PUT, DELETE `/models/{model_id}` | Admin | PUT takes `{provider_id, config, reason}`. DELETE takes `{reason}` and disables the model |
| GET, POST `/models/{model_id}/pricing` | Admin | List historical versions or publish with `{pricing: {rates}, reason}`. Publish an initial price before enabling a new model |
| GET, POST `/users/{user_id}/credits` | Admin | Read ledger entries or adjust with `{amount_microcredits, expires_at?, reason}`. Send a JSON integer or an exact decimal integer string. Use a negative amount to deduct |
| GET `/spend` | Admin | Persisted global and provider spend and holds with their current effective caps |
| GET `/usage` | Admin | Filter by `provider_id`, `model_id`, `request_id`, `user_id`, or `status`. Results include verified units and actual provider cost when available |
| POST `/usage/{request_id}/reconcile` | Admin | `{usage, reason}` with complete verified cumulative usage. Settlement uses pinned pricing. An identical retry returns the existing charge |
| POST `/users/{user_id}/traces/search` | Admin | Search one owner's traces with `{reason}` and the existing trace query filters |
| POST `/users/{user_id}/traces/{trace_id}/metadata-access` | Admin | `{reason}` returns the scoped trace waterfall |
| POST `/users/{user_id}/traces/{trace_id}/content-access` | Admin | `{reason}` returns redacted, unexpired Android diagnostic content subject to the user's content consent |
| GET, PATCH `/settings` | Super Admin | Read effective settings or replace the `settings` or `starter` object with `{version, reason, settings?, starter?}` |
| GET, PUT `/flags` | Super Admin | Read effective flags or replace all five booleans with `{version, reason, flags}` |
| GET `/audit` | Admin | Newest events first. Optional `actor_id` and exact `action` filters |

An Admin can suspend, reactivate, adjust credits for, or reconcile usage for regular users. Role and account-status changes must target a different account. The last active Super Admin must transfer responsibility before deleting their own account. Provider adapter and upstream model identities remain stable. Operators can discover and import models. Super Admins manage provider settings and write-only credentials. The backend stores AES-256-GCM encrypted credential versions in a restricted PostgreSQL schema; only isolated test fixtures use in-memory secrets. See the [provider operations runbook](catalogue.md).

## Runtime settings and flags

`GET /api/v1/config` is available to any authenticated active account. It returns `version`, the five flags, live session duration, the per-user request limit, and retention limits. Managed Android chat can use this contract with an existing Dialo session. The server checks policy at admission, dispatch, and running-request authorization checkpoints.

- Flag names are `chat`, `live`, `images`, `history`, and `tracing`. All default to enabled. History and tracing still apply user consent independently.
- Quotas are per-user, per-model and per-capability requests per UTC minute. Send caps as exact decimal strings with up to ten fractional digits, or as JSON integers. Zero global caps and zero or absent provider caps block spend. `provider_caps_usd` is a replacement map keyed by existing provider IDs. Removing a key denies new spend for that provider.
- `starter` contains `amount_microcredits` and nullable `expiry_days`. Changes apply to future one-time registration grants. A starter write accepts an integer or an exact decimal integer string. The settings response exposes `amount_microcredits_exact` for browser clients. History and trace retention use days. Shortening retention clamps existing expiry timestamps. Increasing retention only affects future records.
- `live_session_seconds` is bounded to 1–480 seconds, with tighter model limits applied. Settings and flags share a version. On a stale write, fetch the current version, review the current values, and resubmit.

The admin API returns `401` for invalid sessions, `403` for disallowed operations, `404` for missing resources or inaccessible trace content, `409` for state or version conflicts, `422` for invalid input, and `503` with `billing_policy_unavailable` for missing or invalid persisted policy. Managed chat and image APIs retain the `feature_disabled`, `spending_cap`, `rate_limited` and `insufficient_credits` errors. Live uses close code 4403 for disabled features.

## Audit and rollout

Each accepted sensitive mutation and diagnostic read records the authenticated actor, target, action, request ID, timestamp, redacted reason, and allowlisted change data. Mutation and audit writes share a transaction. PostgreSQL rejects updates, deletes, and truncation of administrative audit rows. The application database role should have only the privileges needed for normal operations. Use a dedicated migration role for schema changes.

For `settings.configure`, the change includes the previous and saved versions,
the before and after settings and starter grant, changed fields, and provider IDs
whose caps changed. Use the billing policy history in **Settings & flags** to review
recent events.
