from datetime import UTC, datetime, timedelta
from uuid import uuid4

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from app.auth.google import GOOGLE_ISSUER, GoogleVerifier
from app.auth.tokens import Tokens
from app.auth.types import AccessIdentity, Client, IdentityUnavailable, InvalidCredential, Purpose
from app.core.config import ConfigurationError, load_settings
from app.main import create_app
from tests.auth_fixtures import WEB_ORIGIN


@pytest.mark.asyncio
async def test_google_separates_audiences_and_normalizes_issuer(auth_settings, google) -> None:
    async with httpx.AsyncClient(transport=httpx.MockTransport(google.fetch)) as http:
        verifier = GoogleVerifier(auth_settings, http)
        credential = google.issue("nonce", "subject", overrides={"iss": "accounts.google.com"})
        native = await verifier.verify(credential, Client.ANDROID)
        web_credential = google.issue("nonce", "subject", Client.WEB)
        browser = await verifier.verify(web_credential, Client.WEB)
        assert native.issuer == browser.issuer == GOOGLE_ISSUER
        assert native.subject == browser.subject == "subject"
        assert native.email == "profile@example.test"
        with pytest.raises(InvalidCredential):
            await verifier.verify(credential, Client.WEB)
        with pytest.raises(InvalidCredential):
            await verifier.verify(web_credential, Client.ANDROID)
        assert google.key_fetches == 1


@pytest.mark.asyncio
@pytest.mark.parametrize(
    "overrides",
    [
        {"iss": "https://example.test"},
        {"aud": "unapproved.apps.googleusercontent.com"},
        {"azp": "unapproved.apps.googleusercontent.com"},
        {"exp": 1},
        {"iat": 4_000_000_000},
        {"nbf": 4_000_000_000},
        {"sub": None},
        {"sub": ""},
        {"nonce": None},
    ],
)
async def test_google_rejects_invalid_claims(auth_settings, google, overrides) -> None:
    async with httpx.AsyncClient(transport=httpx.MockTransport(google.fetch)) as http:
        with pytest.raises(InvalidCredential):
            await GoogleVerifier(auth_settings, http).verify(
                google.issue("nonce", "subject", overrides=overrides), Client.ANDROID
            )


@pytest.mark.asyncio
async def test_google_requires_a_real_signature_and_bounds_profile(auth_settings, google) -> None:
    async with httpx.AsyncClient(transport=httpx.MockTransport(google.fetch)) as http:
        verifier = GoogleVerifier(auth_settings, http)
        signed = google.issue("nonce", "subject")
        body, signature = signed.rsplit(".", 1)
        tampered = body + "." + ("B" if signature[0] == "A" else "A") + signature[1:]
        for invalid in ["bad-encoding", tampered, jwt.encode({}, None, algorithm="none")]:
            with pytest.raises(InvalidCredential):
                await verifier.verify(invalid, Client.ANDROID)
        bounded = await verifier.verify(
            google.issue(
                "nonce",
                "subject",
                overrides={
                    "name": "x" * 201,
                    "picture": "http://example.test/",
                    "email_verified": False,
                },
            ),
            Client.ANDROID,
        )
        assert bounded.display_name is bounded.picture_url is bounded.email is None


@pytest.mark.asyncio
async def test_google_fails_closed_and_throttles_failed_key_fetches(auth_settings, google) -> None:
    fetches = 0

    def unavailable(request: httpx.Request) -> httpx.Response:
        nonlocal fetches
        fetches += 1
        raise httpx.ConnectError("stored-error-canary", request=request)

    async with httpx.AsyncClient(transport=httpx.MockTransport(unavailable)) as http:
        verifier = GoogleVerifier(auth_settings, http)
        for _ in range(2):
            with pytest.raises(IdentityUnavailable) as error:
                await verifier.verify(google.issue("nonce", "subject"), Client.ANDROID)
            assert "stored-error-canary" not in str(error.value)
    assert fetches == 1


def test_challenge_signature_binds_client_purpose_session_and_expiry(auth_settings) -> None:
    tokens = Tokens(auth_settings)
    session_id = uuid4()
    challenge = tokens.challenge(Client.ANDROID, Purpose.DELETE_ACCOUNT, session_id)
    assert tokens.challenge_expiry(
        challenge, Client.ANDROID, Purpose.DELETE_ACCOUNT, session_id
    ) > datetime.now(UTC)
    for client, purpose, sid in [
        (Client.WEB, Purpose.DELETE_ACCOUNT, session_id),
        (Client.ANDROID, Purpose.SIGN_IN, session_id),
        (Client.ANDROID, Purpose.DELETE_ACCOUNT, uuid4()),
    ]:
        with pytest.raises(InvalidCredential):
            tokens.challenge_expiry(challenge, client, purpose, sid)
    timestamp, random, signature = challenge.split(".")
    with pytest.raises(InvalidCredential):
        tokens.challenge_expiry(
            f"{timestamp}.{random}.{signature[:-1]}!",
            Client.ANDROID,
            Purpose.DELETE_ACCOUNT,
            session_id,
        )
    old_nonce_data = f"1.{random}"
    old_signature = tokens._sign_challenge(old_nonce_data, Client.ANDROID, Purpose.SIGN_IN, None)
    with pytest.raises(InvalidCredential):
        tokens.challenge_expiry(
            f"{old_nonce_data}.{old_signature}", Client.ANDROID, Purpose.SIGN_IN
        )


def test_access_jwt_rejects_wrong_type_signature_and_claims(auth_settings) -> None:
    from app.auth.settings import private_key

    tokens = Tokens(auth_settings)
    identity = AccessIdentity(uuid4(), uuid4())
    now = datetime.now(UTC)
    signed = tokens.access(identity, now, now + timedelta(seconds=30))
    assert tokens.verify_access(signed) == identity
    claims = jwt.decode(signed, options={"verify_signature": False})
    key = private_key(auth_settings.jwt_signing_key)
    for field, invalid in [
        ("iss", "wrong"),
        ("aud", "wrong"),
        ("sid", "not-uuid"),
        ("jti", 1),
        ("sub", None),
        ("exp", 0),
        ("nbf", claims["exp"] + 30),
        ("iat", claims["exp"] + 30),
    ]:
        with pytest.raises(InvalidCredential):
            tokens.verify_access(
                jwt.encode(
                    claims | {field: invalid}, key, algorithm="EdDSA", headers={"typ": "at+jwt"}
                )
            )
    for invalid in [
        jwt.encode(claims, key, algorithm="EdDSA", headers={"typ": "JWT"}),
        jwt.encode(
            claims, key, algorithm="EdDSA", headers={"typ": "at+jwt", "crit": ["foo"], "foo": True}
        ),
        jwt.encode(
            claims, Ed25519PrivateKey.generate(), algorithm="EdDSA", headers={"typ": "at+jwt"}
        ),
        jwt.encode(claims, None, algorithm="none", headers={"typ": "at+jwt"}),
    ]:
        with pytest.raises(InvalidCredential):
            tokens.verify_access(invalid)


def test_production_api_requires_auth_but_migrations_can_load_db_settings(monkeypatch) -> None:
    monkeypatch.setenv("DIALO_ENVIRONMENT", "production")
    monkeypatch.setenv("DIALO_DATABASE_URL", "postgresql://operator@localhost/dialo_test")
    monkeypatch.setenv(
        "DIALO_PROVIDER_ENCRYPTION_KEY", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    )
    with pytest.raises(ConfigurationError, match="DIALO_AUTH"):
        create_app(load_settings())


def test_nested_auth_environment_loads_without_exposing_invalid_secret(
    auth_settings, monkeypatch
) -> None:
    monkeypatch.setenv("DIALO_ENVIRONMENT", "production")
    monkeypatch.setenv("DIALO_DATABASE_URL", "postgresql://operator@localhost/dialo_test")
    monkeypatch.setenv(
        "DIALO_PROVIDER_ENCRYPTION_KEY", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    )
    for name, value in auth_settings.model_dump(mode="json").items():
        import json

        actual = getattr(auth_settings, name)
        if hasattr(actual, "get_secret_value"):
            value = actual.get_secret_value()
        monkeypatch.setenv(
            f"DIALO_AUTH__{name.upper()}",
            json.dumps(value) if isinstance(value, list) else str(value),
        )
    assert load_settings().auth == auth_settings
    monkeypatch.setenv("DIALO_AUTH__IDENTITY_KEY", "invalid-identity-canary")
    with pytest.raises(ConfigurationError, match="DIALO_AUTH__IDENTITY_KEY") as error:
        load_settings()
    assert "invalid-identity-canary" not in str(error.value)


@pytest.mark.parametrize("origin", ["*", "http://localhost", WEB_ORIGIN + "/", "https://a@b.test"])
def test_insecure_browser_origins_are_refused(auth_settings, origin) -> None:
    config = auth_settings.model_dump() | {"browser_origins": [origin]}
    with pytest.raises(ValueError, match="exact HTTPS origins"):
        type(auth_settings).model_validate(config)


@pytest.mark.asyncio
async def test_auth_body_limit_uses_safe_error_and_leaves_probes_working(
    client: httpx.AsyncClient,
) -> None:
    response = await client.post("/api/v1/auth/google", json={"id_token": "x" * 17_000})
    assert response.status_code == 413
    assert response.json()["error"]["request_id"] == response.headers["X-Request-ID"]
    assert (await client.get("/healthz")).status_code == 200
