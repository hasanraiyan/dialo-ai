import asyncio
import json
import re

import httpx
from pydantic import BaseModel

from app.catalogue.adapters import ProviderError, check_status
from app.catalogue.models import Provider
from app.catalogue.schemas import GEMINI_MODEL_PATTERN, UPSTREAM_PATTERN
from app.catalogue.service import SelectedCredential

_MODEL = re.compile(UPSTREAM_PATTERN)
_CURSOR = re.compile(r"[A-Za-z0-9_+=/.:-]{1,512}")
_MAX_BYTES = 2 * 1024 * 1024
_MAX_MODELS = 5000


class DiscoveredModel(BaseModel):
    upstream_id: str
    display_name: str


class DiscoveryPage(BaseModel):
    models: list[DiscoveredModel]
    next_cursor: str | None = None


async def discover(
    http: httpx.AsyncClient,
    provider: Provider,
    credential: SelectedCredential,
    cursor: str | None,
    limit: int,
) -> DiscoveryPage:
    if provider.base_url is None:
        raise ProviderError("provider_unavailable")
    gemini = provider.adapter == "gemini"
    key = credential.key.get_secret_value()
    headers = {"x-goog-api-key": key} if gemini else {"Authorization": f"Bearer {key}"}
    params: dict[str, str | int] = {}
    offset = 0
    if gemini:
        params["pageSize"] = limit
        if cursor is not None:
            if not _CURSOR.fullmatch(cursor):
                raise ProviderError("invalid_cursor")
            params["pageToken"] = cursor
    elif cursor is not None:
        if not cursor.isascii() or not cursor.isdecimal() or len(cursor) > 4:
            raise ProviderError("invalid_cursor")
        offset = int(cursor)
    try:
        async with (
            asyncio.timeout(8),
            http.stream(
                "GET",
                provider.base_url + "/models",
                headers=headers,
                params=params,
                follow_redirects=False,
            ) as response,
        ):
            check_status(response.status_code)
            raw = bytearray()
            async for block in response.aiter_bytes():
                if len(raw) + len(block) > _MAX_BYTES:
                    raise ProviderError("response_too_large")
                raw.extend(block)
        payload = json.loads(raw)
        if not isinstance(payload, dict):
            raise ValueError
        rows = payload["models" if gemini else "data"]
        if not isinstance(rows, list) or len(rows) > _MAX_MODELS:
            raise ValueError
        seen: dict[str, DiscoveredModel] = {}
        for item in rows:
            if not isinstance(item, dict):
                continue
            model = item.get("name" if gemini else "id")
            if not isinstance(model, str):
                continue
            if gemini:
                if not model.startswith("models/"):
                    continue
                model = model.removeprefix("models/")
                methods = item.get("supportedGenerationMethods")
                supported = {"generateContent", "streamGenerateContent", "bidiGenerateContent"}
                if not re.fullmatch(GEMINI_MODEL_PATTERN, model) or (
                    isinstance(methods, list)
                    and not any(
                        isinstance(method, str) and method in supported for method in methods
                    )
                ):
                    continue
            if len(model) > 160 or not _MODEL.fullmatch(model) or key in model:
                continue
            name = item.get("displayName" if gemini else "name")
            if not isinstance(name, str) or key in name:
                name = model
            name = "".join(char for char in name if char.isprintable()).strip()
            seen.setdefault(
                model, DiscoveredModel(upstream_id=model, display_name=name[:100] or model)
            )
        next_cursor = None
        if gemini:
            token = payload.get("nextPageToken")
            if token is not None:
                if (
                    not isinstance(token, str)
                    or not _CURSOR.fullmatch(token)
                    or token == cursor
                    or key in token
                ):
                    raise ValueError
                next_cursor = token
            if len(seen) > limit:
                raise ValueError
        elif offset + limit < len(seen):
            next_cursor = str(offset + limit)
        return DiscoveryPage(
            models=list(seen.values())[offset : offset + limit], next_cursor=next_cursor
        )
    except (TypeError, ValueError, KeyError, RecursionError):
        raise ProviderError("invalid_response") from None
    except (TimeoutError, httpx.TimeoutException):
        raise ProviderError("upstream_timeout") from None
    except httpx.HTTPError:
        raise ProviderError("upstream_unavailable") from None
