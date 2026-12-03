import base64
import json
from collections.abc import AsyncGenerator
from dataclasses import dataclass
from io import BytesIO
from typing import Annotated, Literal, Self

from anyio import to_thread
from fastapi import Request
from PIL import Image
from pydantic import Field, model_validator
from starlette.datastructures import UploadFile
from starlette.formparsers import MultiPartException, MultiPartParser

from app.catalogue.schemas import Input, PublicID
from app.credits.wallet import CreditError

MAX_INPUT_IMAGE_BYTES = 4 * 1024 * 1024
MAX_EDIT_BYTES = 2 * MAX_INPUT_IMAGE_BYTES + 32 * 1024
MAX_OUTPUT_IMAGE_BYTES = 8 * 1024 * 1024
MAX_OUTPUT_BASE64 = 4 * ((MAX_OUTPUT_IMAGE_BYTES + 2) // 3)
MAX_GENERATION_BYTES = 32 * 1024
DIMENSIONS = {"1024x1024": (1024, 1024), "1536x1024": (1536, 1024), "1024x1536": (1024, 1536)}
_FORMATS = {"JPEG": "image/jpeg", "PNG": "image/png", "WEBP": "image/webp"}


class ImageOptions(Input):
    model: PublicID
    prompt: Annotated[str, Field(min_length=1, max_length=8000, repr=False)]
    n: Annotated[int, Field(strict=True, ge=1, le=1)] = 1
    size: Literal["1024x1024", "1536x1024", "1024x1536"] = "1024x1024"
    quality: Literal["auto", "low", "medium", "high"] = "medium"
    output_format: Literal["png", "jpeg", "webp"] = "png"
    response_format: Literal["b64_json"] = "b64_json"

    @model_validator(mode="after")
    def valid_prompt(self) -> Self:
        if not self.prompt.strip() or len(self.prompt.encode("utf-8")) > 16_000:
            raise ValueError("Invalid image prompt.")
        return self


@dataclass(frozen=True, repr=False)
class ImageFile:
    data: bytes
    mime: str
    size: tuple[int, int]
    alpha: bool


@dataclass(frozen=True, repr=False)
class ImageRequest:
    options: ImageOptions
    source: ImageFile | None = None
    mask: ImageFile | None = None


class _ImageForm(MultiPartParser):
    # The whole body is bounded before parsing. Keep temporary uploads in memory.
    spool_max_size = MAX_EDIT_BYTES


async def _bounded(request: Request, limit: int) -> bytearray:
    result = bytearray()
    async for chunk in request.stream():
        if len(result) + len(chunk) > limit:
            raise CreditError("body_too_large")
        result.extend(chunk)
    return result


def inspect_image(data: bytes) -> ImageFile:
    try:
        with Image.open(BytesIO(data), formats=tuple(_FORMATS)) as image:
            mime = _FORMATS[image.format or ""]
            width, height = image.size
            if (
                not (1 <= width <= 2048 and 1 <= height <= 2048)
                or getattr(image, "n_frames", 1) != 1
            ):
                raise ValueError
            image.load()
            alpha = False
            if mime == "image/png" and ("A" in image.getbands() or "transparency" in image.info):
                alpha = image.convert("RGBA").getchannel("A").getextrema() != (255, 255)
            if image.getexif().get(274) not in (None, 1):
                width, height = (
                    (height, width) if image.getexif()[274] in (5, 6, 7, 8) else (width, height)
                )
            return ImageFile(data, mime, (width, height), alpha)
    except (
        OSError,
        ValueError,
        KeyError,
        OverflowError,
        SyntaxError,
        Image.DecompressionBombError,
    ):
        raise CreditError("invalid_image") from None


async def parse_request(request: Request, *, edit: bool) -> ImageRequest:
    content_type = request.headers.get("content-type", "").split(";", 1)[0].strip().lower()
    if not edit:
        if content_type != "application/json":
            raise CreditError("invalid_image_payload")
        try:
            options = ImageOptions.model_validate(
                json.loads(await _bounded(request, MAX_GENERATION_BYTES))
            )
        except (ValueError, RecursionError):
            raise CreditError("invalid_image_payload") from None
        return ImageRequest(options)
    if content_type != "multipart/form-data":
        raise CreditError("invalid_image_payload")
    raw = await _bounded(request, MAX_EDIT_BYTES)

    async def stream() -> AsyncGenerator[bytes, None]:
        yield bytes(raw)

    try:
        form = await _ImageForm(
            request.headers, stream(), max_files=2, max_fields=8, max_part_size=16_384
        ).parse()
    except (MultiPartException, ValueError):
        raise CreditError("invalid_image_payload") from None

    try:
        fields: dict[str, str | int] = {}
        images: dict[str, ImageFile] = {}
        seen = set()
        for name, value in form.multi_items():
            if name not in {"image", "mask"} | ImageOptions.model_fields.keys() or name in seen:
                raise CreditError("invalid_image_payload")
            seen.add(name)
            if isinstance(value, UploadFile):
                if (
                    name not in {"image", "mask"}
                    or value.size is None
                    or value.size > MAX_INPUT_IMAGE_BYTES
                ):
                    raise CreditError("invalid_image")
                checked = await to_thread.run_sync(inspect_image, await value.read())
                if value.content_type != checked.mime:
                    raise CreditError("invalid_image")
                images[name] = checked
            else:
                if name in {"image", "mask"}:
                    raise CreditError("invalid_image_payload")
                fields[name] = 1 if name == "n" and value == "1" else value
        source, mask = images.get("image"), images.get("mask")
        if source is None:
            raise CreditError("invalid_image_payload")
        if mask and (mask.mime != "image/png" or not mask.alpha or mask.size != source.size):
            raise CreditError("invalid_image_mask")
        try:
            options = ImageOptions.model_validate(fields)
        except ValueError:
            raise CreditError("invalid_image_payload") from None
        return ImageRequest(options, source, mask)
    finally:
        await form.close()


def validate_result(image: str, options: ImageOptions) -> None:
    if not image or len(image) > MAX_OUTPUT_BASE64:
        raise ValueError
    raw = base64.b64decode(image, validate=True)
    if len(raw) > MAX_OUTPUT_IMAGE_BYTES:
        raise ValueError
    verified = inspect_image(raw)
    if (
        verified.mime
        != {"jpeg": "image/jpeg", "png": "image/png", "webp": "image/webp"}[options.output_format]
        or verified.size != DIMENSIONS[options.size]
    ):
        raise ValueError
