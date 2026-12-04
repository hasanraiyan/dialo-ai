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

## Encrypted provider credentials

Local and production operation require `DIALO_PROVIDER_ENCRYPTION_KEY`: strict
base64 encoding of exactly 32 cryptographically random bytes. Generate it with
`python -c "import base64,secrets; print(base64.b64encode(secrets.token_bytes(32)).decode())`.
Provision it from a protected runtime secret source, separately from database
backups, OAuth credentials and JWT signing material. Never put it in source
control, PostgreSQL, the admin UI, logs or diagnostic endpoints. Startup rejects
missing or malformed keys and never creates a replacement automatically.
In-memory credentials exist only in isolated test fixtures; local keys persist
across process restarts in PostgreSQL.

The application encrypts each provider value with AES-256-GCM using a fresh
96-bit nonce. The stable AAD is the byte string
`b"dialo-provider-secret\\x00" + struct.pack(">I16sII", schema_version,
credential_uuid_bytes, credential_value_version, key_version)`. Both the
reference and authenticated data bind the value to its credential and immutable
version. A reference has the form
`dialo-db:v1:<32-lowercase-hex-credential-uuid>:<positive-value-version>`.
Stored schema/key versions, nonce, ciphertext, reference and credential
ownership are validated; malformed data, unavailable key versions and
authentication failures make the credential unavailable. The application does
not fall back to plaintext or another store.

Ciphertext and legacy Google Secret Manager references are stored under the
`dialo_private` PostgreSQL schema. Keep that schema out of Supabase's exposed
PostgREST schemas. The migration revokes access from `PUBLIC` and, when present,
the `anon`, `authenticated` and `service_role` roles. Do not grant those roles
access. The runtime database role needs `USAGE` on `dialo_private` and
`SELECT`, `INSERT`, `UPDATE` and `DELETE` on `provider_secrets`; it does not need
access to `legacy_provider_secret_references`. Keep migration ownership and
runtime grants separate where possible, and do not give broad schema privileges.
For a dedicated runtime role, grant only the needed object privileges as the
schema owner:

```sql
GRANT USAGE ON SCHEMA dialo_private TO dialo_runtime;
GRANT SELECT, INSERT, UPDATE, DELETE
    ON TABLE dialo_private.provider_secrets TO dialo_runtime;
```

Keep `dialo_private` out of Supabase's exposed schemas; do not add an RLS policy
or PostgREST endpoint for provider secrets. The API accesses this table only
through its trusted backend database role.
The application connects using verified PostgreSQL TLS in production. Restrict
and audit database access, and protect database backups and encryption key
backups independently; application-level encryption does not replace database
least privilege.

## Rotation, incidents and endpoint protection

Rotate a credential to create a new immutable encrypted value version. The
credential row lock serializes version allocation across instances. The new
ciphertext, active reference, audit event and removal of retired ciphertext share
one database transaction. A rollback restores the old active value and removes
the uncommitted new one. Revocation disables the credential and removes all its
encrypted values atomically; an in-flight request that already resolved a key
may finish. Disable a key to suspend selection without destroying its encrypted
value. Revoke the key with the upstream vendor as well if exposed or if it must
immediately stop working.

Use the following key-version rollout for key rotation:

1. Back up PostgreSQL and separately secure the active key material.
2. Provision the new key in the authorized old-key map on every instance.
   Keep the current active key version unchanged and verify all instances can
   read existing ciphertext.
3. After all instances are ready, set the new active key version everywhere.
   During a mixed rollout, every instance must have both keys; otherwise a
   request routed to an instance without the record's key fails closed.
4. With all writers on the new active key version, run
   `python -m app.catalogue.rekey`. It locks credential rows in stable order,
   verifies each old value, re-encrypts with fresh nonces and correct AAD, checks
   the new ciphertext, and commits the batch atomically. Re-running it validates
   all stored ciphertext and should report `0` values re-encrypted.
5. Confirm the migration command completed and old key versions are no longer
   present, retain tested backups and recovery material, then remove the old key
   from runtime configuration only after all instances have restarted with the
   new keyring.

Do not roll application instances that lack the new keyring while any newly
encrypted rows depend on it. If key material is lost or mismatched, restore the
authorized key from a protected backup; never regenerate a replacement for
existing records. Restore PostgreSQL and key material as a coordinated recovery
set. A database-only restore cannot recover provider credentials.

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

Back up the database and plan a maintenance window. Drain all old application
revisions before applying `0010_encrypted_provider_secrets`: older revisions
expect legacy credential references and cannot read the new encrypted format.
Provide and verify the encryption key on every new instance before enabling
credential management or provider traffic.

Revision `0010_encrypted_provider_secrets` creates the restricted schema and
ciphertext table, archives current and retired Google Secret Manager references
in a private legacy-reference table, clears them from active credential rows and
disables affected credentials. It does not access or delete remote Google
secrets, attempt to reconstruct plaintext, or change provider/model identities,
pricing, balances, usage, traces or audit history. Re-onboard providers with new
keys through the existing Super Admin API/UI. Legacy references cannot be
decrypted by this store. Old local `MemorySecrets` values that disappeared after
a backend restart are unrecoverable and must also be re-onboarded.

Downgrading `0010` is refused while encrypted credential rows or active
`dialo-db:` references exist. An operator must first revoke/re-onboard as
appropriate and securely export or remove all encrypted values; then downgrade
restores archived legacy reference metadata but always leaves affected
credentials disabled. Test upgrade, refused downgrade, and re-upgrade only on an
isolated disposable PostgreSQL database. Never test migrations against a
production or remote Supabase database.

For rollout rollback, prefer rolling forward with corrected configuration.
Do not start old binaries after migration: they cannot use encrypted values and
may treat credentials as absent. Keep backups and old keys until integrity and
provider reads have been verified. A database restore and the matching external
key backup are both required for disaster recovery.

## Verification

Run `python -m pytest` with disposable loopback PostgreSQL and the website
Playwright suite using its isolated backend fixture. Before any live rollout,
repeat a discovery and controlled chat smoke in a dedicated non-production account
with a low cap and a test wallet. Use short prompts and verify actual token usage,
correlation IDs, price and provider attribution. Verify streaming, image editing
and generation, or Live separately if the provider advertises those features.
Rotate the test credential, repeat the request, and then revoke the key. These
manual checks can incur upstream charges.
