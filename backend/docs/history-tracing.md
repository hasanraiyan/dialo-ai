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

Backend chat, image, and live inference create metadata spans when metadata tracing is enabled. Chat and image spans can contain redacted text only in the separate trace-content table when content consent is enabled; image bytes and live audio are never copied into trace content. Inference responses expose `X-Dialo-Trace-ID`, `X-Dialo-Inference-ID`, and `X-Dialo-Backend-Span-ID`. Clients can pass the trace ID and parent span ID in `X-Dialo-Trace-ID` and `X-Dialo-Parent-Span-ID` to correlate Android spans with cloud work.

`POST /api/v1/traces/ingest` accepts at most 100 spans and 2 MiB per authenticated request. `trace_id` and `span_id` are UUIDs; `(user, span_id)` is the idempotency key. A batch retry returns accepted and duplicate counts. Parent spans may arrive later or be absent. The detail response computes duration where timestamps are ordered and marks spans partial when timing or parent data is missing. Inverted timestamps are retained as clock-skewed with no computed duration. Client-reported usage is diagnostic only and never feeds credit accounting.

`GET /api/v1/traces` lists own trace summaries; `GET /api/v1/traces/{trace_id}` returns the own span tree and waterfall timing data. Missing parent spans are marked partial. `DELETE /api/v1/traces/{trace_id}` deletes the metadata tree and associated content. `DELETE /api/v1/traces/{trace_id}/content` deletes only the sensitive content.

Regular user trace responses never include sensitive content. An active `admin` or `super_admin` can request content only through `POST /api/v1/admin/users/{owner_id}/traces/{trace_id}/content-access`, with a reason. The owner must have content tracing enabled. The access is written to `trace_content_access_audits` before any content is returned. Content is redacted at ingestion and is never written to operational logs.

## Retention and account deletion

Defaults are 30 days for conversations and trace metadata/content. Configure `DIALO_HISTORY_RETENTION_DAYS` and `DIALO_TRACE_RETENTION_DAYS` (1–3650 days); the cleanup interval is `DIALO_RETENTION_CLEANUP_INTERVAL_SECONDS` (60–86400 seconds, default one hour). Expired conversations and traces are removed by the background cleanup task; reads also exclude expired records. Account deletion removes conversations, spans, separated content, and preferences in the same transaction as account erasure. Sensitive-access audit rows are retained separately.

Cloud deletion does not erase Android-local data or promise immediate removal from database backups. Confirm the deployment's backup retention and deletion lag before production release.
