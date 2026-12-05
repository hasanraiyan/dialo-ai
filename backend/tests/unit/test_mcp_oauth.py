import base64
import hashlib
from unittest.mock import patch

from fastapi.testclient import TestClient
from mcp.server.auth.provider import AccessToken

from app.core.config import Settings
from app.main import create_app
from app.mcp_oauth.service import verify_pkce_s256
from app.mcp_oauth.verifier import DialoTokenVerifier
from app.mcp_server.tasks import map_call_status_to_task_status


def test_pkce_s256_verification() -> None:
    verifier = "a" * 43
    challenge = (
        base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest())
        .rstrip(b"=")
        .decode("ascii")
    )
    assert verify_pkce_s256(verifier, challenge) is True
    assert verify_pkce_s256("wrong" * 10, challenge) is False
    assert verify_pkce_s256("short", challenge) is False


def test_oauth_discovery_and_mcp_requires_bearer_token() -> None:
    app = create_app(
        Settings(
            environment="test",
            database_url="postgresql+asyncpg://user:pass@localhost:5432/dialo",
        )
    )
    with TestClient(app) as client:
        as_meta = client.get("/.well-known/oauth-authorization-server")
        assert as_meta.status_code == 200
        body = as_meta.json()
        assert body["client_id_metadata_document_supported"] is True
        assert "S256" in body["code_challenge_methods_supported"]

        pr_meta = client.get("/.well-known/oauth-protected-resource")
        assert pr_meta.status_code == 200
        assert pr_meta.json()["resource"].endswith("/mcp")

        mcp_resp = client.post("/mcp", json={"jsonrpc": "2.0", "id": 1, "method": "tools/list"})
        assert mcp_resp.status_code == 401


def test_authenticated_mcp_initialize_and_tools_list() -> None:
    async def fake_verify(self: DialoTokenVerifier, token: str) -> AccessToken | None:
        return AccessToken(
            token=token,
            client_id="chatgpt",
            scopes=["devices:read"],
            claims={"user_id": "01a240e4-3c63-7456-98ba-cf5d56d75628"},
        )

    app = create_app(
        Settings(
            environment="test",
            database_url="postgresql+asyncpg://user:pass@localhost:5432/dialo",
        )
    )
    with (
        patch.object(DialoTokenVerifier, "verify_token", fake_verify),
        TestClient(app) as client,
    ):
        resp = client.post(
            "/mcp",
            headers={
                "Authorization": "Bearer test_tok",
                "Accept": "application/json, text/event-stream",
            },
            json={
                "jsonrpc": "2.0",
                "id": 1,
                "method": "initialize",
                "params": {
                    "protocolVersion": "2024-11-05",
                    "capabilities": {},
                    "clientInfo": {"name": "test", "version": "1.0"},
                },
            },
        )
        assert resp.status_code == 200
        assert "Dialo Telephony" in resp.text
        assert '"tasks"' in resp.text


def test_mcp_task_status_mapping() -> None:
    assert map_call_status_to_task_status("accepted") == "working"
    assert map_call_status_to_task_status("in_progress") == "working"
    assert map_call_status_to_task_status("awaiting_approval") == "input_required"
    assert map_call_status_to_task_status("completed") == "completed"
    assert map_call_status_to_task_status("cancelled") == "cancelled"
    assert map_call_status_to_task_status("failed") == "failed"
