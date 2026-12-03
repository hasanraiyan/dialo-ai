# Dialo Cloud image gateway

Use an Android Dialo session access token as the bearer credential and select
an image model returned by `GET /v1/models`. Android reads the
`dialo_capabilities` field to distinguish generation from editing. The
`/api/v1/models` catalogue includes limits and credit pricing.

| Operation | Endpoint | Request |
| --- | --- | --- |
| Generate | `POST /v1/images/generations` | JSON with `model` and `prompt` |
| Edit | `POST /v1/images/edits` | Multipart with `model`, `prompt`, and one `image` file. An optional `mask` is a matching transparent PNG. |

Both endpoints accept one output (`n=1`), `size` values of `1024x1024`,
`1536x1024` or `1024x1536`, and `quality` values of `low`, `medium`,
`high` or `auto`. The default is a square, medium-quality PNG. Set
`output_format` to `jpeg` or `webp` for the corresponding raster format.
Responses contain `created` and one `data[].b64_json` image. The gateway
returns bounded inline data from the selected provider.

Each edit file can be up to 4 MiB and 2048 pixels per edge. The gateway
accepts single-frame JPEG, PNG and WebP files with verified MIME types.
The edit body limit is 8 MiB plus 32 KiB of framing. The output image limit is
8 MiB. A request's optional `Idempotency-Key` is scoped to the authenticated
account. A reused key returns 409 after the first reservation commits. Clients
can use the inference ID to check usage history after an interrupted request.

## Model matrix

| Upstream model | Generation | Edit | Settlement source |
| --- | --- | --- | --- |
| `gpt-image-2.6-flare` | Supported | Opt in per Dialo model | Direct Images API token usage |
| `gpt-image-2.6-sunburst` | Supported | Opt in per Dialo model | Direct Images API token usage |

Catalogue operators enable these models with `image` and, where appropriate,
`image_edit`. Set `max_input_tokens` and `max_output_tokens` to verified
model allowances for the enabled input sizes and output size/quality
combinations. Editing also requires `image_input_token_ceiling` per uploaded
image. The gateway reserves the configured output ceiling because resolution
and quality affect token use. Configure rates for `input_token`,
`image_input_token`, and `image_output_token` using the provider's current
published pricing. These profiles use token rates and count one output image
for response validation. No dollar rates or enabled models are seeded.

The gateway enforces the wallet, request limits, and provider spending cap
before forwarding. If the provider confirms usage, settlement uses the
pinned price and verified token counts. If usage is missing or inconsistent,
the reservation remains pending for reconciliation. A disconnect cancels the
upstream transport and preserves any verified report already received.

Operational logs contain request correlation and status metadata. Connect
`X-Request-ID` and `X-Dialo-Inference-ID` to the usage record. Uploaded and
generated image content is transient. The absolute request deadline defaults
to 120 seconds and is configurable via `DIALO_IMAGE_TIMEOUT_SECONDS` and the
model's session limit.

The Android contract uses the same JSON and multipart shapes as its OpenAI
image adapter. A controlled Android smoke test should generate and edit a test
image, decode both results, replay an idempotency key, and verify the two
reservations in PostgreSQL.

References are available in the [OpenAI image generation guide](https://developers.openai.com/api/docs/guides/image-generation),
[image edits API reference](https://developers.openai.com/api/reference/resources/images/methods/edit),
and [OpenAI pricing](https://developers.openai.com/api/docs/pricing).
