# Dialo Voice API

Use a Dialo account bearer token to create a project with `POST /api/v1/projects`.
Grant the project access to an existing Android device with
`PUT /api/v1/projects/{project_id}/devices/{device_id}`. The account must own the
device. To use a web session for a write, send the configured browser origin and
`X-Dialo-CSRF: 1`.

Create a live key with `POST /api/v1/projects/{project_id}/api-keys`. The request
takes a name, one or more scopes, an optional device ID, and an expiry in days.
The response includes the bearer secret once. Project-wide keys see the
project’s granted devices. Device-bound keys see only their specified device.

| Scope | Use |
| --- | --- |
| `devices:read` | Device list, status, SIMs and capabilities |
| `calls:create` | Outbound native or managed AI calls |
| `calls:read` | Call status, history and lifecycle events |
| `calls:control` | Cancel pending calls and hang up active calls |

Send `Authorization: Bearer <secret>` to Voice endpoints. Use
`POST /api/v1/calls` with `to` in E.164 format, `device_id`, and an optional
`sim_id`. Set `mode` to `native` for a person on the device to handle the call,
or to `managed_ai` with an `agent.instructions` value. Native calling requires
a connected Android client that reports native support. The Android device must
have remote calling enabled.

A successful request returns HTTP 202. Include an `Idempotency-Key` when
retrying. The same key and request in a project return the existing call.
Reusing a key with different inputs returns HTTP 409. Poll
`GET /api/v1/calls/{call_id}` for lifecycle status. For call history, pass the
returned `next_cursor` as the next request’s `before` parameter.

To rotate an active key, use `POST /api/v1/projects/{project_id}/api-keys/{key_id}/rotate`.
The replacement keeps the original scope, device binding and expiry, and the
old key is revoked in the same transaction. Use `DELETE` on the key resource to
revoke a key without replacing it.

Export the Voice API contract from the backend directory for client generation.

```sh
python -m app.developer.openapi > voice-openapi.json
npx --yes openapi-typescript@7.10.1 voice-openapi.json -o voice-types.ts
```

The [JavaScript and TypeScript SDK](../../sdk/typescript/README.md) uses this
contract for request and response types.

The [Python SDK](../../sdk/python/README.md) supports synchronous and asynchronous
clients. See [developer operations](developer-operations.md) for the sandbox and
webhook signing contract.
