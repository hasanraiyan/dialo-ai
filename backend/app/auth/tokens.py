import hmac
import re
from base64 import urlsafe_b64encode
from datetime import UTC, datetime, timedelta
from hashlib import sha256
from secrets import token_urlsafe
from uuid import UUID

import jwt

from app.auth.settings import AuthSettings, identity_key, private_key
from app.auth.types import AccessIdentity, Client, InvalidCredential, Purpose
from app.core.identifiers import new_uuid7

REFRESH_PATTERN = r"^[A-Za-z0-9_-]{43}$"
_NONCE = re.compile(r"([0-9]{1,12})\.([A-Za-z0-9_-]{22})\.([A-Za-z0-9_-]{43})")


def digest(value: str) -> bytes:
    return sha256(value.encode()).digest()


class Tokens:
    def __init__(self, settings: AuthSettings) -> None:
        self.settings = settings
        self._key = private_key(settings.jwt_signing_key)
        self._public_key = self._key.public_key()
        self._identity_key = identity_key(settings.identity_key)
        self._nonce_key = hmac.digest(self._identity_key, b"dialo:google:nonce:v1", "sha256")

    def access(self, identity: AccessIdentity, issued: datetime, expires: datetime) -> str:
        return jwt.encode(
            {
                "iss": self.settings.jwt_issuer,
                "aud": self.settings.jwt_audience,
                "sub": str(identity.user_id),
                "sid": str(identity.session_id),
                "iat": issued,
                "nbf": issued,
                "exp": expires,
                "jti": str(new_uuid7()),
            },
            self._key,
            algorithm="EdDSA",
            headers={"typ": "at+jwt"},
        )

    def verify_access(self, value: str) -> AccessIdentity:
        if len(value) > 2048:
            raise InvalidCredential
        try:
            header = jwt.get_unverified_header(value)
            if header.get("typ") != "at+jwt" or header.get("crit") is not None:
                raise InvalidCredential
            claims = jwt.decode(
                value,
                self._public_key,
                algorithms=["EdDSA"],
                audience=self.settings.jwt_audience,
                issuer=self.settings.jwt_issuer,
                options={
                    "strict_aud": True,
                    "require": ["iss", "aud", "sub", "sid", "iat", "nbf", "exp", "jti"],
                },
            )
            times = [claims[name] for name in ("iat", "nbf", "exp")]
            if any(type(value) is not int for value in times):
                raise InvalidCredential
            issued, valid, expires = times
            if not issued <= valid < expires <= issued + self.settings.access_seconds:
                raise InvalidCredential
            UUID(claims["jti"])
            return AccessIdentity(UUID(claims["sub"]), UUID(claims["sid"]))
        except (jwt.InvalidTokenError, ValueError, TypeError, OverflowError, AttributeError):
            raise InvalidCredential from None

    def google_subject(self, issuer: str, subject: str) -> bytes:
        message = f"dialo:google:subject:v1\0{issuer}\0{subject}".encode()
        return hmac.digest(self._identity_key, message, "sha256")

    def _sign_challenge(self, data: str, client: Client, purpose: Purpose, sid: UUID | None) -> str:
        message = f"{client}\0{purpose}\0{sid or ''}\0{data}".encode()
        return (
            urlsafe_b64encode(hmac.digest(self._nonce_key, message, "sha256")).rstrip(b"=").decode()
        )

    def challenge(self, client: Client, purpose: Purpose, sid: UUID | None = None) -> str:
        data = f"{int(datetime.now(UTC).timestamp())}.{token_urlsafe(16)}"
        return f"{data}.{self._sign_challenge(data, client, purpose, sid)}"

    def challenge_expiry(
        self, nonce: str, client: Client, purpose: Purpose, sid: UUID | None = None
    ) -> datetime:
        match = _NONCE.fullmatch(nonce)
        if not match:
            raise InvalidCredential
        timestamp, random, signature = match.groups()
        now = datetime.now(UTC)
        age = int(now.timestamp()) - int(timestamp)
        if not 0 <= age < self.settings.challenge_seconds:
            raise InvalidCredential
        expected = self._sign_challenge(f"{timestamp}.{random}", client, purpose, sid)
        if not hmac.compare_digest(signature, expected):
            raise InvalidCredential
        return datetime.fromtimestamp(int(timestamp), UTC) + timedelta(
            seconds=self.settings.challenge_seconds
        )
