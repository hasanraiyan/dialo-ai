# Developer console, sandbox, and signed webhooks

The account dashboard at `/dashboard/developers` uses the same Google session
as the user dashboard. Project owners can manage scopes, Android grants, API
keys, recent calls, and webhook delivery. Secrets are displayed once.

The sandbox at `POST /api/v1/projects/{project_id}/sandbox/calls` accepts
`answered`, `busy`, `no_answer`, or `failed`. It returns a simulated timeline
immediately. It requires the account session and never creates a call job,
contacts an Android device, or emits a live webhook.

## Configure webhooks

Apply migration `0019_developer_webhooks` before starting the updated backend.
Set the same high-entropy `DIALO_WEBHOOK_SIGNING_KEY` on all delivery workers.
For a new environment, generate one with `openssl rand -hex 32` and keep it in
your deployment secret store. Changing it changes existing endpoint signing
secrets, so coordinate replacement endpoints with consumers before changing it.

Live project call status transitions enqueue deliveries in the same database
transaction as the status update. Each endpoint receives an HTTPS POST.
Resolve and pin the public destination again on every attempt, keep TLS
verification enabled, and deny redirects. Delivery is at least once. The
worker retries failures up to six attempts, and a project owner can replay
failed deliveries. Delivery records are retained for seven days after success
or failure.

Verify `X-Dialo-Signature` before decoding the request body. Its format is
`t=<Unix seconds>,v1=<hex HMAC-SHA256>`. Sign the timestamp, a dot, and the
exact raw request bytes using the endpoint's `whsec_...` secret. Enforce a
five-minute timestamp tolerance and deduplicate using the payload event ID.
The Python SDK exports a verifier.

## Private beta gates

The automated routing test covers 100 simulated device connections and 25
cross-instance commands. It uses simulated sockets and an isolated database.
Record actual carrier call completion, routing latency, duplicate dial count,
and reconnect behavior on authorized SIM-equipped devices before enrollment.
Complete a production security review and record the approved beta cohort
before enabling access.
