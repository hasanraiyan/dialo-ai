# Provider catalogue

Apply Alembic revision `0003_catalogue` before opening catalogue traffic. The catalogue
starts empty. An operator with a verified `Principal` can use the transactional
`CatalogueAdmin` service to configure it. Provider changes require `super_admin`.
Model and pricing changes allow `admin` and `super_admin`.

1. Configure a provider with a stable ID, a registered adapter, and the provider's approved
   credential reference. Use `openai` or `gemini` as the adapter key.
2. Configure a disabled model with a stable public ID, upstream ID, capability and limits.
3. Publish the complete price schedule, then enable the model and provider. Call these
   methods inside an async database transaction. Disabling either record withdraws the model.

`GET /api/v1/models` and `GET /api/v1/models/{model_id}` are public. Only enabled models
with a registered adapter and a price version appear. The detail endpoint returns 404
for unavailable models. Provider keys and references are private.

Each publication appends a version. Pricing is stored as exact decimal strings per
usage unit, including upstream USD cost, markup multiplier and the configured Dialo
credit rate. The credit rate is explicit because the plan does not define a USD-to-credit
conversion. Use the pricing UUID returned by the catalogue lookup when pinning a price
for future metering. Keep migration ownership separate from the runtime database role.

## Credentials and endpoints

For local development, add `OPENAI_API_KEY` and `GEMINI_API_KEY` to your environment
or the ignored `backend/.env` and use the corresponding `env:openai` or `env:gemini`
references. Set `OPENAI_BASE_URL` and `GEMINI_BASE_URL` if you want to declare the
approved bases explicitly. The accepted values are `https://api.openai.com/v1` and
`https://generativelanguage.googleapis.com/v1beta`. Requests use TLS and do not follow
redirects or use proxies from the process environment.

For production, set `DIALO_PROVIDERS__SECRET_REFERENCES` to a JSON object mapping each
adapter key to its approved Secret Manager version, for example
`{"openai":"projects/my-project/secrets/dialo-openai/versions/1"}`. Mount that exact
version as `/var/run/dialo-provider-secrets/openai`. Do the same for Gemini. Grant the
Cloud Run runtime service account `roles/secretmanager.secretAccessor` individually on
each approved secret. Update the deployment mapping, mounted version and provider
reference together when rotating credentials. Production rejects inline API keys.

## Adapter checks

The adapters implement text chat completion and streaming. The public inference
routes, Live, and image integrations are deferred to their respective phases.
Providers are selected through the registry. A future provider can register an adapter
and approved secret reference once its capabilities and commercial terms are verified.

Run `python -m pytest tests/unit/test_provider_adapters.py` for mocked HTTP contracts.
To exercise the real upstreams, set `DIALO_RUN_PROVIDER_SMOKE=1`, then provide
`OPENAI_API_KEY` / `OPENAI_SMOKE_MODEL` and `GEMINI_API_KEY` / `GEMINI_SMOKE_MODEL`
as process environment variables and run:

```text
python -m pytest tests/unit/test_provider_smoke.py
```

Each configured provider receives a short non-streaming request and a short streaming
request. Use a verified text model approved for the test account. These calls may incur
provider charges.


Provider references: [OpenAI Chat Completions](https://developers.openai.com/api/reference/resources/chat), [Gemini GenerateContent](https://ai.google.dev/api/generate-content), and [Cloud Run secret mounts](https://cloud.google.com/run/docs/configuring/services/secrets).
