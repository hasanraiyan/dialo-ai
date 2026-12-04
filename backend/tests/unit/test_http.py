import asyncio
import json
import logging
from io import StringIO
from uuid import UUID, uuid4

import pytest
from fastapi import FastAPI, HTTPException, Request
from httpx import ASGITransport, AsyncClient
from pydantic import BaseModel

from app.auth.settings import AuthSettings
from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.core.logging import JsonFormatter, request_id_context
from app.main import create_app
from tests.auth_fixtures import WEB_ORIGIN

pytestmark = pytest.mark.asyncio


async def test_generated_request_id_and_propagation(client: AsyncClient) -> None:
    response = await client.get("/healthz")
    assert UUID(response.headers["x-request-id"]).version == 4
    for supplied in [str(uuid4()).upper(), str(new_uuid7())]:
        response = await client.get("/healthz", headers={"X-Request-ID": supplied})
        assert response.headers["x-request-id"] == supplied.lower()


@pytest.mark.parametrize("supplied", ["", "a" * 65, "untrusted-value", "a\r\nb", str(UUID(int=0))])
async def test_invalid_request_id_is_replaced(client: AsyncClient, supplied: str) -> None:
    response = await client.get("/healthz", headers={"X-Request-ID": supplied})
    assert UUID(response.headers["x-request-id"]).version == 4
    assert response.headers["x-request-id"] != supplied


async def test_duplicate_request_id_is_replaced(client: AsyncClient) -> None:
    supplied = str(uuid4())
    response = await client.get("/healthz", headers=[("x-request-id", supplied)] * 2)
    assert UUID(response.headers["x-request-id"]).version == 4
    assert response.headers["x-request-id"] != supplied


async def test_http_error_uses_safe_message_and_preserves_allow_header(
    app: FastAPI, client: AsyncClient
) -> None:
    @app.get("/denied")
    async def denied() -> None:
        raise HTTPException(403, detail="private-exception-message")

    for method, path, status, code in [
        ("GET", "/absent", 404, "not_found"),
        ("POST", "/healthz", 405, "method_not_allowed"),
        ("GET", "/denied", 403, "forbidden"),
    ]:
        response = await client.request(method, path)
        assert response.status_code == status
        assert response.json()["error"]["code"] == code
        assert response.json()["error"]["request_id"] == response.headers["x-request-id"]
        assert "private-exception-message" not in response.text
        if status == 405:
            assert "GET" in response.headers["allow"]


async def test_request_validation_omits_raw_input(app: FastAPI, client: AsyncClient) -> None:
    class Data(BaseModel):
        count: int

    @app.post("/validate")
    async def validate(body: Data) -> Data:
        return body

    response = await client.post("/validate", json={"count": "private-validation-input"})
    assert response.status_code == 422
    assert response.json() == {
        "error": {
            "code": "validation_error",
            "message": "The request is invalid.",
            "request_id": response.headers["x-request-id"],
        }
    }


async def test_logs_exclude_raw_urls_headers_payloads_and_exception_text(
    app: FastAPI, client: AsyncClient, caplog: pytest.LogCaptureFixture
) -> None:
    @app.post("/example/{slug}")
    async def fail(request: Request, slug: str) -> None:
        body = await request.body()
        raise RuntimeError(f"{request.url} {request.headers} {body!r} {slug}")

    stream = StringIO()
    handler = logging.StreamHandler(stream)
    handler.setFormatter(JsonFormatter())
    logger = logging.getLogger()
    logger.addHandler(handler)
    try:
        with caplog.at_level(logging.INFO):
            response = await client.post(
                "/example/private-path?token=private-query",
                headers={
                    "Authorization": "Bearer private-token",
                    "Cookie": "session=private-cookie",
                    "X-Request-ID": "private-id",
                },
                json={"prompt": "private-prompt", "audio": "private-audio"},
            )
            logging.getLogger("sqlalchemy.engine").warning(
                "Could not connect to %s", "postgresql://person:private-db-password@db.example/db"
            )
    finally:
        logger.removeHandler(handler)

    assert response.status_code == 500
    request_id = response.headers["x-request-id"]
    assert response.json() == {
        "error": {
            "code": "internal_error",
            "message": "The request could not be completed.",
            "request_id": request_id,
        }
    }
    assert "private-" not in stream.getvalue()
    assert all(
        "private-" not in record.getMessage()
        for record in caplog.records
        if record.name.startswith("app.")
    )
    records = [json.loads(line) for line in stream.getvalue().splitlines()]
    requests = [record for record in records if record["logger"] == "app.core.middleware"]
    assert {record["event"] for record in requests} == {"internal_error", "request_completed"}
    assert len(requests) == 2
    for record in requests:
        assert record["request_id"] == request_id
        assert record["route"] == "/example/{slug}"
        assert record["method"] == "POST"
        assert record["status"] == 500
        assert record["timestamp"]
        assert record["duration_ms"] >= 0
        if record["event"] == "internal_error":
            assert record["error_type"] == "RuntimeError"
            assert any("test_http.py" in frame for frame in record["traceback"])


async def test_request_context_is_isolated_under_concurrency(
    app: FastAPI, client: AsyncClient
) -> None:
    barrier = asyncio.Barrier(6)

    @app.get("/overlap")
    async def overlap(request: Request) -> dict[str, str | None]:
        await barrier.wait()
        return {"state": request.state.request_id, "context": request_id_context.get()}

    ids = [str(uuid4()) for _ in range(6)]
    async with asyncio.timeout(5):
        responses = await asyncio.gather(
            *(client.get("/overlap", headers={"X-Request-ID": value}) for value in ids)
        )
    assert request_id_context.get() is None

    for response, expected in zip(responses, ids, strict=True):
        assert response.headers["x-request-id"] == expected
        assert response.json() == {"state": expected, "context": expected}


async def test_cors_headers_are_preserved_on_unhandled_500_responses(
    settings: Settings, auth_settings: AuthSettings
) -> None:
    app = create_app(settings.model_copy(update={"auth": auth_settings}))

    @app.get("/boom")
    async def boom() -> None:
        raise RuntimeError("boom")

    async with AsyncClient(transport=ASGITransport(app=app), base_url="http://test") as test_client:
        response = await test_client.get("/boom", headers={"Origin": WEB_ORIGIN})

    assert response.status_code == 500
    assert response.headers["access-control-allow-origin"] == WEB_ORIGIN
    assert response.headers["access-control-allow-credentials"] == "true"


async def test_validation_and_http_errors_are_logged_in_production(
    settings: Settings, auth_settings: AuthSettings
) -> None:
    class Payload(BaseModel):
        count: int

    prod_app = create_app(
        settings.model_copy(update={"environment": "production", "auth": auth_settings})
    )

    @prod_app.post("/items/{item_id}")
    async def update_item(item_id: str, body: Payload) -> dict[str, object]:
        if item_id == "conflict":
            raise HTTPException(409, detail="item_conflict")
        return {"item_id": item_id, "count": body.count}

    stream = StringIO()
    handler = logging.StreamHandler(stream)
    handler.setFormatter(JsonFormatter())
    root_logger = logging.getLogger()
    previous_level = root_logger.level
    root_logger.setLevel(settings.log_level)
    root_logger.addHandler(handler)
    try:
        async with AsyncClient(
            transport=ASGITransport(app=prod_app), base_url="http://test"
        ) as prod_client:
            val_res = await prod_client.post(
                "/items/abc", json={"count": "private-bad-value"}
            )
            http_res = await prod_client.post("/items/conflict", json={"count": 1})
    finally:
        root_logger.removeHandler(handler)
        root_logger.setLevel(previous_level)

    assert val_res.status_code == 422
    assert http_res.status_code == 409
    assert "private-bad-value" not in stream.getvalue()

    records = [json.loads(line) for line in stream.getvalue().splitlines()]
    val_logs = [r for r in records if r["event"] == "validation_error"]
    assert len(val_logs) == 1
    assert val_logs[0]["severity"] == "WARNING"
    assert val_logs[0]["request_id"] == val_res.headers["x-request-id"]
    assert val_logs[0]["method"] == "POST"
    assert val_logs[0]["route"] == "/items/{item_id}"
    assert val_logs[0]["status"] == 422
    assert val_logs[0]["code"] == "validation_error"
    assert val_logs[0]["errors"][0]["loc"] == ["body", "count"]
    assert val_logs[0]["errors"][0]["type"] == "int_parsing"

    http_logs = [r for r in records if r["event"] == "http_error"]
    assert len(http_logs) == 1
    assert http_logs[0]["severity"] == "WARNING"
    assert http_logs[0]["request_id"] == http_res.headers["x-request-id"]
    assert http_logs[0]["method"] == "POST"
    assert http_logs[0]["route"] == "/items/{item_id}"
    assert http_logs[0]["status"] == 409
    assert http_logs[0]["code"] == "conflict"
    assert http_logs[0]["detail"] == "item_conflict"
