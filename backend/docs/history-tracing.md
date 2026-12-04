# Cloud history and tracing

The history and trace APIs are under `/api/v1` and require an authenticated Dialo session. Responses are `no-store`; all records are scoped to the authenticated user. PostgreSQL migration `0007_history_tracing` creates the preference, conversation, span, separate trace-content, and sensitive-access audit tables.

## Independent preferences

`GET /api/v1/preferences` returns current consent and configured retention:

```json
{
  "history_enabled": false,
  "metadata_tracing_enabled": true,
  "trace_content_enabled": false,
  "history_retention_days": 30,
  "trace_retention_days": 30
}
```

`PATCH /api/v1/preferences` updates one or more of `history_enabled`, `metadata_tracing_enabled`, and `trace_content_enabled`. History and trace-content capture are off by default; sanitized metadata tracing is on by default and must be disclosed to users. The controls are independent. Disabling a control stops future capture. Existing history can be deleted per conversation; existing trace content can be deleted per trace or expires with its trace. Turning off content consent immediately prevents diagnostic access to retained content.

## Conversation history

`POST /api/v1/conversations` explicitly saves a conversation only when history is enabled. It accepts a bounded title and up to 100 text-only `user`/`assistant` messages (256 KiB total). It does not import prior device conversations or save gateway payloads automatically. The server redacts common bearer, credential, password, and OTP patterns before storage. Do not send SIM recordings/transcripts, contacts, private memory/files, or attachments.

`GET /api/v1/conversations` lists the authenticated user's unexpired conversations. `GET /api/v1/conversations/{id}` returns its text messages, and `DELETE /api/v1/conversations/{id}` permanently deletes that conversation and its messages. Disabling history does not remove existing conversations; users can delete them individually.

## Trace ingestion and viewing

Backend chat, image, and live inference send best-effort metadata spans when metadata tracing is enabled. Gateway payloads mix user text, conversation context, and potentially private tool material, so gateways record timings, model, usage, and outcome only. Android can explicitly submit selected diagnostic text through ingestion after collecting separate consent and redacting at source. BYOK and isolated SIM activity, tool arguments and results, contacts, memory, files, and audio are outside the collection contract. Previously stored backend content is excluded from diagnostic access and expires with its associated span. Inference responses expose `X-Dialo-Trace-ID`, `X-Dialo-Inference-ID`, and `X-Dialo-Backend-Span-ID`. Clients can pass the trace ID and parent span ID in `X-Dialo-Trace-ID` and `X-Dialo-Parent-Span-ID` to correlate Android spans with cloud work.

`POST /api/v1/traces/ingest` accepts at most 100 spans and 2 MiB per authenticated Android request. `trace_id` and `span_id` are UUIDs; `(user, span_id)` is the idempotency key. A batch retry returns accepted and duplicate counts. Parent spans may arrive later or be absent. The detail response computes duration where timestamps are ordered and marks spans partial when timing or parent data is missing. Inverted timestamps are retained as clock-skewed with no computed duration. A trace can group an agent run and successive inference requests under one trace ID. Android should generate a new trace ID for each run, generate a span ID for each instrumented stage, and send the local parent ID to the gateway. Preserve IDs on retries. Metadata must contain operational labels and counts only. Client-reported usage is diagnostic only and never feeds credit accounting.

`DIALO_TRACE_SAMPLE_RATE` controls the fraction of traces retained (0–1, default 1). Sampling uses the same owner and trace IDs for Android and backend spans. When spans are sampled out, ingestion includes a `sampled_out` count. Backend telemetry is bounded and can be dropped under load or during instance shutdown.

`GET /api/v1/traces` lists own trace summaries with optional `from_time` (inclusive) and `to_time` (exclusive) bounds on the last stored span time, plus `model`, `provider`, and `status` filters; `GET /api/v1/traces/{trace_id}` returns the own span tree and waterfall timing data. The waterfall includes per-span duration and offset from the earliest available start. Backend spans correlated with a settled request for the same owner include optional verified usage and charged microcredits as a decimal string. Android-reported usage remains diagnostic. The API detaches unresolved or cyclic parent edges and marks the affected spans partial. `DELETE /api/v1/traces/{trace_id}` deletes the metadata tree and associated content. `DELETE /api/v1/traces/{trace_id}/content` deletes only the sensitive content.

Regular user trace responses never include sensitive content. An active `admin` or `super_admin` can request content only through `POST /api/v1/admin/users/{owner_id}/traces/{trace_id}/content-access`, with a reason. The owner must have content tracing enabled. The access is written to `trace_content_access_audits` before any content is returned. Content is redacted at ingestion and is never written to operational logs.

## Retention and account deletion

Defaults are 30 days for conversations and trace metadata/content. Configure `DIALO_HISTORY_RETENTION_DAYS` and `DIALO_TRACE_RETENTION_DAYS` (1–3650 days); the cleanup interval is `DIALO_RETENTION_CLEANUP_INTERVAL_SECONDS` (60–86400 seconds, default one hour). Expired conversations and traces are removed by the background cleanup task; reads also exclude expired records. A deployment that scales the API to zero can schedule `python -m app.observability.retention` against its database to run cleanup independently. Account deletion removes conversations, spans, separated content, and preferences in the same transaction as account erasure. Sensitive-access audit rows are retained separately.

Cloud deletion does not erase Android-local data or promise immediate removal from database backups. Confirm the deployment's backup retention and deletion lag before production release.

## Client rollout

The Phase 8 backend exposes authenticated endpoints and correlation headers. The Android Cloud integration must disclose default metadata tracing, read the current server preferences before capture, and start history collection only for new Cloud conversations after opt-in. It must never upload existing local history on opt-in or sign-in. The website can use the same preferences and owner-scoped read/delete APIs. Native capture and dashboard wiring belong to phases 10 and 11 in the implementation plan.
