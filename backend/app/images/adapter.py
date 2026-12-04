import json
from dataclasses import dataclass
from typing import Protocol

import httpx
from pydantic import SecretStr

from app.catalogue.adapters import ProviderError, check_status, record_provider_request_id
from app.catalogue.schemas import UsageUnit
from app.images.protocol import MAX_OUTPUT_BASE64, ImageRequest

BILLING_UNITS = frozenset(
    {UsageUnit.INPUT_TOKEN, UsageUnit.IMAGE_INPUT_TOKEN, UsageUnit.IMAGE_OUTPUT_TOKEN}
)


@dataclass(frozen=True, repr=False)
class ImageResult:
    image: str | None
    usage: dict[UsageUnit, int]
    complete_usage: bool


class ImageAdapter(Protocol):
    def supports(self, model: str, *, edit: bool) -> bool: ...
    async def run(self, model: str, key: SecretStr, request: ImageRequest) -> ImageResult: ...


def token_count(value: object) -> int | None:
    return value if type(value) is int and 0 <= value <= 10_000_000 else None


def usage_from(payload: object) -> tuple[dict[UsageUnit, int], bool]:
    if not isinstance(payload, dict):
        return {}, False
    cached = payload.get("cached_tokens", 0)
    if type(cached) is not int or cached != 0:
        return {}, False
    verified = {}
    input_total = token_count(payload.get("input_tokens"))
    details = payload.get("input_tokens_details")
    text = photo = None
    if isinstance(details, dict):
        cached = details.get("cached_tokens", 0)
        if type(cached) is not int or cached != 0:
            return {}, False
        text, photo = (token_count(details.get(key)) for key in ("text_tokens", "image_tokens"))
        if input_total is None or (text or 0) + (photo or 0) <= input_total:
            if text is not None:
                verified[UsageUnit.INPUT_TOKEN] = text
            if photo is not None:
                verified[UsageUnit.IMAGE_INPUT_TOKEN] = photo
    output = token_count(payload.get("output_tokens"))
    output_details = payload.get("output_tokens_details")
    # Direct GPT Image raster generation bills image output only. Explicit breakdowns
    # override the aggregate if supplied, and unexpected modalities require review.
    image_output = output
    if isinstance(output_details, dict):
        image_output = token_count(output_details.get("image_tokens"))
    if image_output is not None and (output is None or image_output <= output):
        verified[UsageUnit.IMAGE_OUTPUT_TOKEN] = image_output
    total = token_count(payload.get("total_tokens"))
    complete = (
        text is not None
        and photo is not None
        and text + photo == input_total
        and output is not None
        and image_output == output
        and total == text + photo + output
        and (not isinstance(output_details, dict) or output_details.get("text_tokens", 0) == 0)
    )
    return verified, complete


class OpenAIImages:
    def __init__(self, client: httpx.AsyncClient, base_url: str) -> None:
        self.client = client
        self.base_url = base_url

    def supports(self, model: str, *, edit: bool) -> bool:
        return bool(model)

    async def run(self, model: str, key: SecretStr, request: ImageRequest) -> ImageResult:
        image = request.source
        if not self.supports(model, edit=image is not None):
            raise ProviderError("unsupported_image_model")
        options = request.options
        body = {
            "model": model,
            "prompt": options.prompt,
            "n": 1,
            "size": options.size,
            "quality": options.quality,
            "output_format": options.output_format,
        }
        headers = {"Authorization": f"Bearer {key.get_secret_value()}"}
        timeout = httpx.Timeout(180, connect=5)
        try:
            if image is None:
                call = self.client.build_request(
                    "POST",
                    self.base_url + "/images/generations",
                    json=body,
                    headers=headers,
                    timeout=timeout,
                )
            else:
                files = {"image": ("source." + image.mime.split("/")[-1], image.data, image.mime)}
                if request.mask is not None:
                    files["mask"] = ("mask.png", request.mask.data, request.mask.mime)
                call = self.client.build_request(
                    "POST",
                    self.base_url + "/images/edits",
                    data=body,
                    files=files,
                    headers=headers,
                    timeout=timeout,
                )
            response = await self.client.send(call, stream=True, follow_redirects=False)
            try:
                record_provider_request_id(response, key)
                check_status(response.status_code)
                raw = bytearray()
                async for block in response.aiter_bytes():
                    if len(raw) + len(block) > MAX_OUTPUT_BASE64 + 64 * 1024:
                        raise ProviderError("response_too_large")
                    raw.extend(block)
                parsed = json.loads(raw)
                if not isinstance(parsed, dict) or "error" in parsed:
                    raise ProviderError("invalid_response")
                usage, complete = usage_from(parsed.get("usage"))
                data = parsed.get("data")
                first = data[0] if isinstance(data, list) and len(data) == 1 else None
                inline = first.get("b64_json") if isinstance(first, dict) else None
                picture = (
                    inline
                    if isinstance(inline, str) and key.get_secret_value() not in inline
                    else None
                )
                return ImageResult(picture, usage, complete)
            finally:
                await response.aclose()
        except httpx.TimeoutException:
            raise ProviderError("upstream_timeout") from None
        except httpx.HTTPError:
            raise ProviderError("upstream_unavailable") from None
        except (ValueError, RecursionError):
            raise ProviderError("invalid_response") from None
