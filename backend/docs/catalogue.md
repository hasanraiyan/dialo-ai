# Dynamic provider operations

Dialo stores provider instances, models, credential metadata and immutable pricing in
PostgreSQL. A provider ID identifies one account and endpoint configuration. The
adapter selects the wire protocol. The same protocol and upstream model ID can be
used by several provider instances with independent credentials, spend caps and
public model IDs.

## Onboard and publish

1. As a Super Admin, add a disabled provider in **Admin → Providers**. Choose
   OpenAI Native, OpenAI-compatible or Gemini Native. Enter the REST base, including
   any provider prefix or version. A host-only value defaults to `/v1` for OpenAI
   protocols and `/v1beta` for Gemini. For Gemini Live, enter the full WSS route,
   including its method path.
2. Add one or more keys, with a label and priority. Lower values are selected first.
   Keys with the same priority are tried in credential ID order. The secret-store
   reference and credential value are private. The displayed suffix comes from
   the credential record ID.
3. Run **Test connection** to verify authentication and the provider's models route.
   The connection test and Fetch Models can run before provider activation.
4. Fetch Models and import the selected entries, or create a model in **Admin →
   Models**. Gemini discovery uses native page tokens. OpenAI protocols paginate the
   bounded list returned by `/models`. An import creates a draft and preserves
   configuration for any existing model with the same provider and upstream ID.
5. Configure capabilities and limits explicitly. Set the input and output limits
   for chat and Live. Image and edit pricing uses input, image input and image
   output token rates. Image editing also needs the image-input ceiling. Chat
   pricing uses input and output token rates. Live uses input, output, audio input
   and audio output token rates. The adapter and model must support the relevant
   protocol and usage format. OpenAI-compatible implementations vary.
6. Publish pricing. The USD provider cost and Dialo credit charge are separate
   exact decimal rates. Every pricing update appends a version. The credit ledger
   pins a pricing UUID for the lifetime of each reservation.
7. Configure positive global and instance-specific USD spending caps in **Settings**.
   Enable the provider. An Admin or Super Admin can now run the controlled chat
   test with an explicit cost confirmation. It uses the operator's wallet and
   normal quotas, metering and spend caps. Diagnostics report status, usage and
   inference ID. The test works on a priced draft before publication.
8. Enable and publish the model. `GET /api/v1/models` and the existing authenticated
   gateway catalogue expose available models. Disable the model or provider, or
   unpublish the model, to withdraw it from new inference. Historical references
   and the credit ledger are retained.

Gemini Live provides audio input and output. Chat supports tools, vision input,
streaming and JSON or JSON Schema output when explicitly configured. OpenAI
Realtime, REST audio, TTS, STT and embeddings have no gateway. Image requests in
OpenAI protocols require inline raster results and the supported usage breakdown.
The gateway never downloads image result URLs.

## Secrets and workload identity

Use a dedicated Google Cloud project for Dialo provider secrets and enable
Secret Manager. Set the backend's `DIALO_GCP_PROJECT` to that project's ID or number.
The Cloud Run runtime service account obtains an access token from its workload
identity metadata endpoint. The application uses Secret Manager's REST API and
stores only pinned numeric versions in PostgreSQL. Bind only the following
permissions to that service account:

| Scope | Custom-role permissions |
| --- | --- |
| Dedicated project | `secretmanager.secrets.create` |
| Secrets whose resource name begins with `projects/PROJECT_NUMBER/secrets/dialo-provider-` | `secretmanager.versions.add`, `secretmanager.versions.access`, `secretmanager.versions.destroy`, `secretmanager.secrets.delete` |

Use a separate conditional project binding for the managed secret prefix. The
creation permission is evaluated on the project. Use separate identities for
deployment, migration and operator cleanup. The normal runtime has no list,
IAM policy mutation or general Secret Manager administrator permissions. Verify
the bindings with an isolated workload before routing production traffic. [Secret
Manager IAM](https://cloud.google.com/secret-manager/docs/access-control) · [Cloud
Run service identity](https://cloud.google.com/run/docs/configuring/services/service-identity)

Local and test environments use an isolated in-memory store with no provider-key
environment fallback. Local secrets expire when the process restarts. Revoke the
old local credential metadata and add a fresh test key through the dashboard.
All provider tests use fixture credentials and mocked upstreams.

## Rotation, incidents and endpoint protection

Rotate a credential to create a new secret version. The database switches the
pinned version and clears cooldown in a single transaction. New requests resolve
the current database configuration. The backend does not cache provider keys
between requests. An in-flight operation can hold a previously resolved key.
The application destroys retired versions after the transaction commits. If cleanup
fails, the response shows pending cleanup. Retrying revocation processes pending
revocation cleanup. Revoking also deletes the managed secret and all its versions.
Disable a key to suspend selection without destroying its secret. Revoke the key
with the upstream vendor as well if it was exposed or must immediately stop working.

The runtime selects the first eligible key. Secret-access failures before dispatch
may select another key. An upstream rate limit or authentication rejection places
the selected credential in cooldown for later requests. The gateway does
not replay dispatched inference or partially streamed results. Per-key request
limits use the same PostgreSQL windows as the other quotas and do not increase
the provider's spending cap. Settlement and reconciliation continue to use the
original provider and price.

Changing a REST or Live endpoint requires revoking the existing keys first.
Endpoint revisions bind new keys to the configuration that received them. All
outbound provider operations require HTTPS or WSS on port 443. URL userinfo,
queries, fragments and unsafe paths are rejected. DNS must return only public
addresses. The actual connection dials a validated numeric IP with the configured
TLS verification hostname. HTTP and WebSocket transports ignore proxy environment
configuration and reject redirects. Responses, frames and discovery are bounded.
Use cloud egress policy as an additional deployment control.

## Migration and recovery

1. Back up PostgreSQL and plan a maintenance window or drain old API revisions.
   The old code expects a provider column removed by this migration. Update the
   workload identity configuration and deploy the new application after a
   dedicated migration job succeeds.
2. From `backend/`, apply `python -m alembic upgrade head`. Revision
   `0009_dynamic_providers` keeps provider, model and pricing IDs and all dependent
   ledger, usage, audit and trace records. It disables existing providers and
   discards old credential references. It preserves existing model status and
   gives existing chat models the streaming capability they previously had.
3. Re-onboard credentials through the Super Admin dashboard. Check legacy model
   capabilities, input/output limits, prices and provider spend caps before
   re-enabling traffic. Remove `OPENAI_API_KEY`, `GEMINI_API_KEY`,
   `OPENAI_BASE_URL`, `GEMINI_BASE_URL`, their `DIALO_PROVIDERS__*` equivalents,
   and `DIALO_PROVIDERS__SECRET_REFERENCES` from deployment configuration.
   Remove legacy provider credential mounts. Keep database, TLS, OAuth, JWT,
   account identity, credit policies and other infrastructure settings.
4. Prefer forward recovery. For a rehearsed older-schema rollback, drain the
   application and run `python -m alembic downgrade 0008_admin_control_plane`.
   This drops dynamic provider endpoint and credential metadata, keeps historical
   identities and pricing, and leaves providers disabled. It does not delete
   Google secrets or restore old references. To roll forward again, re-onboard
   keys. Reconcile any former managed secrets with a separate authorized cleanup
   identity. The historical baseline migration retains its original column name
   for upgrades from old installations.

A database flush failure after writing a secret triggers compensating cleanup.
On a process crash, upstream timeout with an unknown write outcome, or ambiguous
database commit, use the managed secret resource list and credential inventory to
reconcile unused secrets or versions. Do not delete a version referenced by a
committed credential. The runtime logs cleanup failures without secret content.

## Verification

Run `python -m pytest` with disposable loopback PostgreSQL and the website
Playwright suite using its isolated backend fixture. Before any live rollout,
repeat a discovery and controlled chat smoke in a dedicated non-production account
with a low cap and a test wallet. Use short prompts and verify actual token usage,
correlation IDs, price and provider attribution. Verify streaming, image editing
and generation, or Live separately if the provider advertises those features.
Rotate the test credential, repeat the request, and then revoke the key. These
manual checks can incur upstream charges.
