# Dialo Voice SDK for JavaScript and TypeScript

This package targets Node.js 20.3 or later. Use a scoped developer API key from
the Dialo account. Keep the key on your server.

```ts
import { Dialo } from "@dialoai/sdk";

const dialo = new Dialo({
  apiKey: process.env.DIALO_API_KEY!,
  baseUrl: process.env.DIALO_API_ORIGIN!,
});

const [device] = await dialo.devices.list();
if (!device) throw new Error("No device granted to this key");

const call = await dialo.calls.create({
  to: "+12025550123",
  device_id: device.device_id,
  mode: "native",
}, {
  idempotencyKey: "appointment-123",
});

const completed = await dialo.calls.wait(call.id, { timeoutMs: 300_000 });
console.log(completed.status);
```

To stream raw `pcm_s16le` (16 kHz mono, 20 ms frames) audio bidirectionally to your own `wss://` server, pass `mode: "external_media"` with `media: { url: "wss://...", direction: "bidirectional", encoding: "pcm_s16le", sample_rate: 16000 }`.

Set `DIALO_API_ORIGIN` to the server origin, for example
`https://api.example.com`. The SDK appends the versioned API paths.

The client retries eligible reads and idempotent call creation by default.
It generates a key for each new call creation request. Pass your own key to
safely repeat the same call request across processes. Cancel and hangup each
send a single request. HTTP errors throw `DialoApiError`, which includes the
status and any Dialo error code and request ID. Timeout errors throw
`DialoTimeoutError`.

Use `dialo.calls.iterate()` to walk all accessible call pages, or
`dialo.calls.list({ before, limit })` for explicit pagination.
All requests accept an optional `AbortSignal`.

## Build from this repository

Run `npm ci`, then `npm test` in this directory. Use `npm pack` to build the installable tarball. To regenerate types, first
install the backend requirements, then run `npm run generate`. Set
`DIALO_PYTHON` to the backend virtual environment’s Python executable if it
is outside your default Python environment. The generated types come from
the running backend code’s OpenAPI contract.
