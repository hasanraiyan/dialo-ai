from base64 import b64encode
from datetime import UTC, datetime
from secrets import token_bytes

import httpx
import jwt
import pytest
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.asymmetric.rsa import generate_private_key
from cryptography.hazmat.primitives.serialization import Encoding, NoEncryption, PrivateFormat
from pydantic import SecretStr

from app.auth.google import GOOGLE_ISSUER, GOOGLE_JWKS
from app.auth.settings import AuthSettings
from app.auth.types import Client

ANDROID_AUD = "dialo-android-server.apps.googleusercontent.com"
ANDROID_PRESENTER = "dialo-android-native.apps.googleusercontent.com"
WEB_AUD = "dialo-web.apps.googleusercontent.com"
WEB_ORIGIN = "https://dialo.example.test"
WEB_HEADERS = {"Origin": WEB_ORIGIN, "X-Dialo-CSRF": "1"}


def make_auth_settings() -> AuthSettings:
    key = Ed25519PrivateKey.generate().private_bytes(
        Encoding.PEM, PrivateFormat.PKCS8, NoEncryption()
    )
    return AuthSettings(
        google_android_audiences=(ANDROID_AUD,),
        google_android_client_ids=(ANDROID_PRESENTER,),
        google_web_client_ids=(WEB_AUD,),
        browser_origins=(WEB_ORIGIN,),
        jwt_issuer="https://api.dialo.example.test",
        jwt_audience="dialo-test-api",
        jwt_signing_key=SecretStr(key.decode()),
        identity_key=SecretStr(b64encode(token_bytes(32)).decode()),
    )


class GoogleAuthority:
    def __init__(self) -> None:
        self.key = generate_private_key(public_exponent=65537, key_size=2048)
        self.jwk = jwt.algorithms.RSAAlgorithm.to_jwk(self.key.public_key(), as_dict=True)
        self.key_fetches = 0

    def fetch(self, request: httpx.Request) -> httpx.Response:
        assert request.method == "GET"
        assert str(request.url) == GOOGLE_JWKS
        self.key_fetches += 1
        return httpx.Response(
            200,
            headers={"Cache-Control": "public, max-age=3600"},
            json={"keys": [self.jwk | {"kid": "fixture-key", "alg": "RS256", "use": "sig"}]},
        )

    def issue(self, nonce, subject, client=Client.ANDROID, *, key=None, overrides=None):
        now = int(datetime.now(UTC).timestamp())
        claims = {
            "iss": GOOGLE_ISSUER,
            "aud": ANDROID_AUD if client is Client.ANDROID else WEB_AUD,
            "azp": ANDROID_PRESENTER if client is Client.ANDROID else WEB_AUD,
            "sub": subject,
            "exp": now + 600,
            "iat": now,
            "nonce": nonce,
            "email": "profile@example.test",
            "email_verified": True,
            "name": "Example Person",
            "picture": "https://photos.example.test/fake",
        }
        return jwt.encode(
            claims | (overrides or {}),
            key or self.key,
            algorithm="RS256",
            headers={"kid": "fixture-key"},
        )


@pytest.fixture
def auth_settings() -> AuthSettings:
    return make_auth_settings()


@pytest.fixture
def google() -> GoogleAuthority:
    return GoogleAuthority()
