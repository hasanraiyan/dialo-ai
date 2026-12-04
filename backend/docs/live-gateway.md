# Gemini Live gateway

Connect to `wss://<dialo-api-host>/v1/live` with a Dialo Android session access token
in the `Authorization: Bearer` header. The first message is a Gemini Live `setup`
using the enabled Dialo model ID. The gateway substitutes the verified upstream
model ID and opens Gemini Live after the credit reservation commits. Wait for
`setupComplete` before sending the next frame.

Configure the Gemini credential through the existing provider configuration.
Enable the model with the `live` capability and set `max_input_tokens` and
`max_output_tokens` to vetted per-turn allowances. Publish prices for
`input_token` and `output_token` (text), `audio_input_token`, and
`audio_output_token`. Configure positive global and Gemini spending caps and a
funded user wallet. A Gemini Live setup reserves two turns of headroom for
in-flight audio and interruption. The reservation includes context re-billing
at each turn and is renewed incrementally.

## Protocol and limits

- Setup supports audio output, system instructions, a prebuilt voice, function
  declarations, audio transcription flags and automatic or explicit activity
  boundaries. Enable a model only after verifying its usage and transcription
  accounting against the provider's billing behavior.
- Send 16-bit mono PCM at 16 kHz as inline base64 audio. Responses carry 24 kHz
  PCM, along with text and transcription events as supplied by the model.
  Use 20–40 ms microphone frames. The gateway accepts at most 250 ms of audio
  per frame, 64 KiB per client message and 256 KiB per provider message. Video,
  resume handles and history seeding are outside this audio/text profile.
- Gemini tool proposals and cancellations retain their IDs. Android executes
  authorized local tools and returns a matching `toolResponse`. Tool declarations
  are limited to client functions. Interruption events are relayed so Android
  can clear its playback buffer.
- One active lease per account is enforced across instances. The gateway checks
  session status and spending caps periodically. The client and provider pumps
  apply backpressure, with a short bound on individual writes.
- Configure the Live session duration in **Admin → Settings & flags** up to 480
  seconds (default 240). Set `DIALO_LIVE_IDLE_TIMEOUT_SECONDS` up to 120 seconds
  (default 45) for the transport idle deadline. A lower model session limit wins. Set the Cloud Run
  request timeout high enough to cover the session plus setup and cleanup. Keep
  HTTP/1.1 WebSocket upgrades available at the edge.
- A native `goAway` warning is relayed, then the sockets close. A new session
  starts with fresh setup, entitlement and budget checks. Clients should wait
  for teardown before reconnecting and handle an active-lease response with
  bounded backoff.

## Usage and recovery

Each completed turn with valid provider usage checkpoints its text and audio
counts in PostgreSQL. Explicitly classified tokens settle against the pinned
price. When the provider reports a total that exceeds its modality breakdown,
the difference is stored as unclassified input or output. Additional headroom
covers the highest plausible exposure without assigning an unverified rate to
those tokens. The session can continue while funds allow. At closure, confirmed
usage settles once and the unattributed amount stays pending for reconciliation.

Missing or invalid terminal reports end the session and preserve the last
durable checkpoint. On a disconnect, revocation or instance loss, the lease and
any outstanding holds are finalized or recovered through the shared ledger.
Provider exposure for unresolved usage remains reserved pending reconciliation.
An operator with authoritative totals can reconcile the remaining difference
with an audit reason. Repeated settlement of the same totals is idempotent.

Use the handshake's `X-Request-ID` and `X-Dialo-Inference-ID` to correlate the
connection and usage record. Diagnostic logs include operational metadata and
those IDs.

## Controlled smoke test

On a physical Android device, use a test wallet and Gemini Live model behind
the gateway. Send a short spoken 16 kHz PCM sample and verify 24 kHz PCM returns
to the device. Interrupt the transport during a response, then open a new
authenticated connection after the previous lease clears. Verify the prior
reservation and the new turn in the credit ledger. Check the modality breakdown
against the provider totals before interpreting a turn as fully settled.

References are available in the [Gemini Live WebSocket API](https://ai.google.dev/api/live),
[Gemini Live billing guidance](https://ai.google.dev/gemini-api/docs/live-api/best-practices),
and [Cloud Run WebSocket documentation](https://docs.cloud.google.com/run/docs/triggering/websockets).
