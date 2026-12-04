import asyncio
import base64
import socket
from uuid import UUID

import httpx
import pytest
from pydantic import SecretStr

from app.catalogue import endpoints
from app.catalogue.discovery import discover
from app.catalogue.models import Provider
from app.catalogue.secrets import CredentialUnavailable, GoogleSecrets, MemorySecrets
from app.catalogue.service import SelectedCredential
from app.live.protocol import LiveError
from app.live.upstream import gemini_connection

CREDENTIAL = UUID("018f0000-0000-7000-8000-000000000001")
KEY = SecretStr("isolated-fake-provider-key")
REDIRECT = "https://blocked.example.test/metadata"


@pytest.mark.parametrize(
    "url",
    [
        "http://public.example.test",
        "https://account:password@public.example.test",
        "https://public.example.test:8443",
        "https://127.0.0.1",
        "https://192.168.1.1",
        "https://169.254.169.254",
        "https://[::1]",
        "https://[::ffff:127.0.0.1]",
        "https://[fe80::1]",
        "https://metadata.google.internal",
        "https://public.example.test/../api",
        "https://public.example.test/path?credential=value",
        "https://public.example.test/#fragment",
        "https://public.example.test/%2e%2e",
    ],
)
def test_endpoint_rejects_unsafe_configuration(url: str) -> None:
    with pytest.raises(ValueError):
        endpoints.normalize_endpoint(url, "https")


@pytest.mark.asyncio
async def test_transport_pins_address_preserves_tls_and_never_follows_redirect(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    calls = []
    loop = asyncio.get_running_loop()

    async def resolve(host: str, port: int, **kwargs: object) -> list:
        calls.append((host, port))
        # The next lookup of the same hostname would return an internal address.
        address = "93.184.216.34" if len(calls) == 1 else "127.0.0.1"
        return [(socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", (address, port))]

    seen = []

    def upstream(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return httpx.Response(307, headers={"Location": REDIRECT})

    monkeypatch.setattr(loop, "getaddrinfo", resolve)
    monkeypatch.setenv("HTTPS_PROXY", "http://127.0.0.1:9")
    transport = endpoints.ProviderTransport()
    monkeypatch.setattr(transport, "transport", httpx.MockTransport(upstream))
    async with httpx.AsyncClient(transport=transport, follow_redirects=False) as http:
        response = await http.get("https://public.example.test/prefix/models")
        assert response.status_code == 307
        assert len(seen) == 1
        assert seen[0].url.host == "93.184.216.34"
        assert seen[0].headers["Host"] == "public.example.test"
        assert seen[0].extensions["sni_hostname"] == "public.example.test"
        assert calls == [("public.example.test", 443)]
        with pytest.raises(httpx.ConnectError):
            await http.get("https://public.example.test/prefix/models")
        assert len(seen) == 1


@pytest.mark.asyncio
async def test_mixed_dns_answers_never_connect_via_http_or_websocket(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    loop = asyncio.get_running_loop()

    async def resolve(host: str, port: int, **kwargs: object) -> list:
        return [
            (socket.AF_INET, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("93.184.216.34", port)),
            (socket.AF_INET6, socket.SOCK_STREAM, socket.IPPROTO_TCP, "", ("fd00::1", port, 0, 0)),
        ]

    def upstream(request: httpx.Request) -> httpx.Response:
        pytest.fail("Prohibited DNS results reached the HTTP transport")

    async def connect(*args: object) -> None:
        pytest.fail("Prohibited DNS results reached the WebSocket transport")

    monkeypatch.setattr(loop, "getaddrinfo", resolve)
    monkeypatch.setattr(loop, "sock_connect", connect)
    transport = endpoints.ProviderTransport()
    monkeypatch.setattr(transport, "transport", httpx.MockTransport(upstream))
    async with httpx.AsyncClient(transport=transport) as http:
        with pytest.raises(httpx.ConnectError):
            await http.get("https://public.example.test/v1/models")
    with pytest.raises(LiveError, match="provider_unavailable"):
        async with gemini_connection("wss://public.example.test/ws/connect", KEY):
            pytest.fail("WebSocket unexpectedly opened")


@pytest.mark.asyncio
async def test_gemini_discovery_pagination_and_redaction() -> None:
    def upstream(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/custom/v1beta/models"
        assert request.headers["x-goog-api-key"] == KEY.get_secret_value()
        assert request.url.params["pageSize"] == "3"
        if request.url.params.get("pageToken") == "next-page":
            return httpx.Response(200, json={"models": [{"name": "models/voice"}]})
        return httpx.Response(
            200,
            json={
                "models": [
                    {"name": "models/alpha", "displayName": KEY.get_secret_value()},
                    {"name": "models/alpha"},
                    {"name": "models/not/a/model"},
                ],
                "nextPageToken": "next-page",
            },
        )

    provider = Provider(
        id="gemini-beta",
        adapter="gemini",
        display_name="Beta",
        enabled=True,
        base_url="https://beta.example.test/custom/v1beta",
    )
    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as http:
        credential = SelectedCredential(CREDENTIAL, "test-reference", KEY)
        page = await discover(http, provider, credential, None, 3)
        assert [(model.upstream_id, model.display_name) for model in page.models] == [
            ("alpha", "alpha")
        ]
        assert page.next_cursor == "next-page"
        page = await discover(http, provider, credential, page.next_cursor, 3)
        assert [model.upstream_id for model in page.models] == ["voice"]
        assert page.next_cursor is None


@pytest.mark.asyncio
async def test_local_store_versions_isolation_and_revocation() -> None:
    store, isolated = MemorySecrets(), MemorySecrets()
    current = await store.create(CREDENTIAL, KEY)
    assert await store.access(current) == KEY
    with pytest.raises(CredentialUnavailable):
        await isolated.access(current)
    next_key = SecretStr("isolated-second-fake-key")
    rotated = await store.rotate(current, next_key)
    await store.destroy(current)
    with pytest.raises(CredentialUnavailable):
        await store.access(current)
    assert await store.access(rotated) == next_key
    await store.remove(rotated)
    with pytest.raises(CredentialUnavailable):
        await store.access(rotated)


@pytest.mark.asyncio
async def test_secret_manager_scope_and_compensating_cleanup() -> None:
    calls = []
    secret = "dialo-provider-" + CREDENTIAL.hex
    parent = f"projects/123456/secrets/{secret}"

    def upstream(request: httpx.Request) -> httpx.Response:
        calls.append((request.method, request.url.path))
        if request.url.host == "169.254.169.254":
            assert request.headers["Metadata-Flavor"] == "Google"
            return httpx.Response(
                200,
                json={"access_token": "fixture-workload-identity", "expires_in": 300},
                headers={"Metadata-Flavor": "Google"},
            )
        assert request.url.host == "secretmanager.googleapis.com"
        assert request.headers["Authorization"] == "Bearer fixture-workload-identity"
        if request.url.path.endswith(":addVersion"):
            assert base64.b64encode(KEY.get_secret_value().encode()) in request.content
            return httpx.Response(503, text=KEY.get_secret_value())
        return httpx.Response(200, json={})

    async with httpx.AsyncClient(transport=httpx.MockTransport(upstream)) as http:
        store = GoogleSecrets(http, "123456")
        with pytest.raises(CredentialUnavailable) as error:
            await store.create(CREDENTIAL, KEY)
        assert KEY.get_secret_value() not in str(error.value)
        assert calls[-1] == ("DELETE", f"/v1/{parent}")
        before = calls.copy()
        with pytest.raises(CredentialUnavailable):
            await store.access(f"projects/654321/secrets/{secret}/versions/1")
        assert calls == before
