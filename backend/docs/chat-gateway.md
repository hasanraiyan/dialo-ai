# Dialo Cloud chat gateway

Use the Dialo API base URL with the `/v1` suffix and a Dialo Android session access
token as the bearer credential. `GET /v1/models` returns enabled, priced inference models
to authenticated sessions. Send the returned model ID to `POST /v1/chat/completions`.
Web sessions can use the model catalogue and account APIs. Cloud chat requires an
Android session. Google ID tokens and upstream provider keys are separate credentials.

## Supported request shape

Send system or developer instructions at the beginning of the message history, then
user, assistant and tool messages. The request supports one completion, text,
function definitions, assistant tool proposals, matched tool results, optional inline
images, and either `max_completion_tokens` or `max_tokens`. SSE is enabled with
`stream: true`. Set `stream_options.include_usage: true` to receive a final usage chunk
when both upstream counts are available. Unknown parameters and malformed tool
histories return safe errors.

Enable `chat_tools` and `chat_image_input` alongside `chat` on verified models.
For image input, configure `max_images` and an `image_input_token_ceiling` per image
that safely covers billing for all supported dimensions on that model. Accepted images
are inline base64 JPEG or PNG with dimensions up to 2048 pixels per side. The gateway
limits the body to 4 MiB, images to 2 MiB each and four per request, and aggregate
text and tool metadata to 128 KiB. The gateway applies lower model limits as configured.
It does not fetch image URLs. Images sent to providers are transient request data.

SSE uses OpenAI-compatible `choices[].delta` frames. The gateway preserves OpenAI
tool indexes, IDs and argument fragments. Gemini's complete function call parts map
to indexed deltas. When needed, the tool ID carries Gemini's opaque thought signature
so Android can round-trip it unchanged. Android decodes proposals locally, runs an
authorized local tool and sends the result with the original ID. The gateway does
not execute tools. Return each result for a proposal batch before the next message.

## Request lifecycle

Configure positive global and provider spend caps and fund the user's wallet before
sending a chat request. Dialo validates the model and feature flags, reserves a
conservative input allowance and bounded output tokens, then starts the upstream
request. The default output ceiling is the lower of 1024 tokens and the model limit
when Android omits an explicit limit. The absolute deadline defaults to 90 seconds
and can be lowered by the model or set with `DIALO_CHAT_TIMEOUT_SECONDS`.

A successful SSE response sends a finish frame and `[DONE]` after finalization.
Failures after HTTP headers send an SSE error object without a success marker.
Cancellation, revocation, or timeout closes the upstream stream. Verified final
usage settles against the pinned price. Missing or incomplete usage leaves the
reservation pending for reconciliation. The gateway stores upstream request IDs that it can
capture for reconciliation. The gateway does not automatically retry or
switch providers.

Use `X-Request-ID` for HTTP correlation. `X-Dialo-Inference-ID` identifies the
reservation and corresponding usage entry. Logs correlate the two IDs without
request content, tool arguments, upstream credentials or response bodies.

The contract tests exercise the Android message shape and both provider adapters
with mock upstreams. A shared SSE fixture is also decoded by Android's existing
chat stream decoder. Provider wire references are available in the
[OpenAI Chat Completions reference](https://developers.openai.com/api/reference/resources/chat),
[Gemini function-calling guide](https://ai.google.dev/gemini-api/docs/function-calling),
and [Gemini image-input guide](https://ai.google.dev/gemini-api/docs/image-understanding).
