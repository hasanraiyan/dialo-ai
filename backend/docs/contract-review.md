# Android and provider contract review

Reviewed against Android sources at `f647382` for Issue #1. The Phase 1 API exposes `/healthz` and `/readyz`. The Android checks below are based on source inspection of the current app and its tests.

## Verified Android behavior

| Area | Current transport and behavior |
| --- | --- |
| Provider selection | `AiStore` distinguishes Gemini, OpenAI and an OpenAI-compatible custom endpoint. It stores provider and model selections by role and encrypts API keys through Android Keystore-backed storage. `AiApi` uses OkHttp for Gemini `/v1beta/models` with `x-goog-api-key` and OpenAI-shaped `/models` with bearer auth. The default OpenAI base already ends in `/v1`. |
| Chat and SSE | `ChatClient` uses the configured provider and key. Gemini uses `streamGenerateContent?alt=sse` and OpenAI-compatible uses `/chat/completions` with `stream: true`. The client reads individual `data:` lines, accepts `[DONE]`, and treats `error` payloads as failures. `OpenAiChatStream` assembles incremental `tool_calls` by index and needs usable call IDs, names and complete arguments before execution. Gemini carries provider-specific parts such as thought signatures across tool turns. |
| Image operations | `ImageService` chooses a provider and model for generation or editing. Its OpenAI-shaped adapter uses `/images/generations` with JSON and `/images/edits` with multipart, both bearer authenticated. Its Gemini adapter sends `generateContent` with `x-goog-api-key`. The Android image job manager handles local file references, job records and result storage. |
| Live voice | `DialoVoiceSession` currently requires a Gemini provider and its saved key. `GeminiLiveClient` opens a direct OkHttp WSS connection using the key in the provider URL and sends `setup`. It waits for `setupComplete` before sending live audio, sends PCM at 16 kHz, consumes 24 kHz output, and handles transcripts, tool calls/results, interruption, turn completion and close. It accepts text and binary frames carrying JSON and can send video frames where the current flow allows them. |
| Errors and cancellation | Chat reads `error.message`, special-cases HTTP 401/403, 404, 429 and transient 502/503/504, and can cancel its OkHttp call. Gemini Live maps handshake failures to user-facing messages and avoids displaying its connection URL. The reviewed chat and live transports have no Dialo request-ID propagation. |
| Device ownership | Chat and voice dispatch tool proposals through the Android tool registry, discovery gateway, permission checks and approval logic. Files, memory, and phone/SIM behaviors belong to Android. Provider choices and keys are part of existing local BYOK configuration. |

[Android Kotlin sources](../../android-companion/app/src/main/java/com/simaigateway/companion/dialer) · [Chat stream decoder](../../android-companion/app/src/main/java/com/simaigateway/companion/dialer/ChatStreamDecoder.kt) · [Live client](../../android-companion/app/src/main/java/com/simaigateway/companion/dialer/GeminiLiveClient.kt)

## Approved boundaries

- Cloud mode uses Dialo-managed inference and native Google Sign-In with Dialo sessions. Server-side authorization, model selection, quotas and credit checks apply before creating an upstream request. Android holds Dialo session credentials separately from its BYOK provider keys. Existing BYOK and manual dialer paths remain available without Dialo login.
- The Dialo control plane is versioned REST under `/api/v1`. Managed chat and image servers use OpenAI-compatible HTTP contracts, including SSE for chat. Managed live voice relays a supported Gemini Live protocol over secure WebSockets.
- Android owns tool discovery, approvals and execution, personal-agent orchestration, device permissions, SIM calls and local memory. The relay transports authorized model requests, tool proposals and necessary tool results. Optional Cloud text history and content tracing require their own consent. Private memory, contacts, SIM transcripts and recordings stay local.
- Gemini and OpenAI are the primary provider targets. Superlinked SIE capability, endpoint shape and commercial terms require adapter-specific verification. The plan defers OpenAI Realtime for managed beta voice, while the Android BYOK implementation remains independent. [Approved plan](../PLAN.md)

## Proposed HTTP and WebSocket behavior

| Boundary | Proposal for integration work |
| --- | --- |
| REST control plane | Use `/api/v1` for native identity and session management, authorized entitlements and extended model capabilities. Send Dialo bearer credentials only to a trusted Dialo API origin. Keep credential records and endpoint selection separate in Cloud and BYOK modes. |
| Inference REST and SSE | Preserve planned `/v1/models`, `/v1/chat/completions`, `/v1/images/generations` and `/v1/images/edits` shapes. Use catalogue capability fields for managed model IDs and validate optional parameters. Start with SSE `data:` events that Android can parse, complete tool deltas and a documented terminal marker. Define safe terminal error and usage handling for failures after headers are sent. Disconnects cancel upstream work and the gateway reconciles verified usage. |
| Secure WebSocket | Use the proposed WSS `/v1/live` route. Send the Dialo credential in the native handshake header and authorize before opening the upstream session. Pass validated Gemini-shaped setup, media, interruption and tool events. Confirm close codes, safe terminal errors, bounded frame size and buffering, backpressure, timeouts and usage reconciliation. Validate model/capabilities before relaying media or accepting a billable session. |
| Error and request ID | HTTP failures use `error.message` and a stable `error.code`. Phase 1 returns `X-Request-ID` and repeats it as `error.request_id`. A Cloud client should send a UUIDv4 or UUIDv7 and capture the server response ID. Carry it across supported terminal SSE and WSS errors, alongside any separate session identifier. Keep prompts, raw provider errors and credentials out of diagnostics. |
| Local tools | Keep tool IDs and result linkage stable across the model stream. Device permissions and Android approval policy gate each execution, including after retries. Tool proposals carry no authority to access local data. |

## Open integration questions and risks

- Define separate Cloud transport or credential injection points with an exact `/v1` base URL contract. Reusing BYOK settings could send credentials to the wrong origin or construct a duplicated version prefix. Verify redirects and cross-origin credential handling.
- Confirm setup, image and video capabilities for opaque catalogue IDs. Chat currently infers some image support from provider and model naming, and Gemini-specific tool replay cannot be assumed to round-trip through a generic OpenAI-compatible format.
- Run Android fixture tests for SSE final markers, usage-only chunks, split tool arguments, post-header errors and user cancellation. The current decoder reads individual `data:` lines and the user-facing error text largely assumes BYOK provider failures.
- Specify how Android handles expired sessions, authorization failures, insufficient credits, quotas and provider outages. Existing BYOK messages describe rejected provider keys and may mislead Cloud users. Decide request-ID display and retry/idempotency boundaries with settlement.
- Run WSS fixture tests for header credentials, setup gating, audio rates, binary/text framing, ping and idle behavior, media interruption and both sides closing. Define reconnect/resumption and avoid replaying billable or non-idempotent input.
- Verify managed provider and model capabilities, upstream usage fields and commercial compatibility in their respective phases. Current Android provider routes and source fixtures do not establish managed gateway compatibility.
