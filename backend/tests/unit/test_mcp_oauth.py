import base64
import hashlib

from fastapi.testclient import TestClient

from app.core.config import Settings
from app.main import create_app
from app.mcp_oauth.service import verify_pkce_s256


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
