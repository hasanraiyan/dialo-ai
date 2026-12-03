import asyncio
import json
import re
from time import monotonic
from urllib.parse import urlsplit

import httpx
import jwt
from cryptography.hazmat.primitives.asymmetric.rsa import RSAPublicKey

from app.auth.settings import AuthSettings
from app.auth.types import Client, GoogleIdentity, IdentityUnavailable, InvalidCredential

GOOGLE_JWKS = "https://www.googleapis.com/oauth2/v3/certs"
GOOGLE_ISSUER = "https://accounts.google.com"
_GOOGLE_ISSUERS = (GOOGLE_ISSUER, "accounts.google.com")


def _profile_field(value: object, limit: int) -> str | None:
    if isinstance(value, str) and 0 < len(value) <= limit and "\x00" not in value:
        return value
    return None


def _picture(value: object) -> str | None:
    picture = _profile_field(value, 2048)
    if picture:
        try:
            url = urlsplit(picture)
            if url.scheme == "https" and url.hostname and url.username is None:
                return picture
        except ValueError:
            pass
    return None


class GoogleVerifier:
    def __init__(self, settings: AuthSettings, http: httpx.AsyncClient) -> None:
        self.settings = settings
        self.http = http
        self._lock = asyncio.Lock()
        self._keys: dict[str, RSAPublicKey] = {}
        self._expires = 0.0
        self._next_fetch = 0.0

    async def _fetch_keys(self) -> None:
        try:
            raw = bytearray()
            async with (
                asyncio.timeout(4),
                self.http.stream("GET", GOOGLE_JWKS) as response,
            ):
                response.raise_for_status()
                async for chunk in response.aiter_bytes(8192):
                    raw.extend(chunk)
                    if len(raw) > 65_536:
                        raise IdentityUnavailable
            keys = {}
            for entry in json.loads(raw)["keys"]:
                if entry.get("kty") != "RSA" or entry.get("alg") != "RS256":
                    continue
                if entry.get("use") != "sig" or not isinstance(entry.get("kid"), str):
                    continue
                key = jwt.PyJWK.from_dict(entry, algorithm="RS256").key
                if isinstance(key, RSAPublicKey) and key.key_size >= 2048:
                    keys[entry["kid"]] = key
            if not keys:
                raise IdentityUnavailable
            cache_control = response.headers.get("cache-control", "").lower()
            cache_age = re.search(r"(?:^|,)\s*max-age=([0-9]{1,10})(?:,|$)", cache_control)
            max_age = min(int(cache_age[1]), 86400) if cache_age else 300
            age = max(int(response.headers.get("age", "0")), 0)
            if "no-store" in cache_control or "no-cache" in cache_control:
                max_age = 0
        except (
            httpx.HTTPError,
            TimeoutError,
            jwt.PyJWTError,
            ValueError,
            KeyError,
            TypeError,
            AttributeError,
        ):
            raise IdentityUnavailable from None
        self._keys = keys
        self._expires = monotonic() + max(0, max_age - age)

    async def _key(self, kid: str) -> RSAPublicKey:
        async with self._lock:
            now = monotonic()
            if now < self._expires and kid in self._keys:
                return self._keys[kid]
            if now >= self._next_fetch:
                self._next_fetch = now + 10
                await self._fetch_keys()
                if kid in self._keys:
                    return self._keys[kid]
                raise InvalidCredential
            if now >= self._expires:
                raise IdentityUnavailable
            raise InvalidCredential

    async def verify(self, token: str, client: Client) -> GoogleIdentity:
        if not 1 <= len(token) <= 8192:
            raise InvalidCredential
        try:
            header = jwt.get_unverified_header(token)
            kid = header.get("kid")
            if (
                header.get("alg") != "RS256"
                or header.get("crit") is not None
                or not isinstance(kid, str)
                or not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", kid)
            ):
                raise InvalidCredential
            audience = (
                self.settings.google_android_audiences
                if client is Client.ANDROID
                else self.settings.google_web_client_ids
            )
            claims = jwt.decode(
                token,
                await self._key(kid),
                algorithms=["RS256"],
                audience=audience,
                issuer=_GOOGLE_ISSUERS,
                options={"require": ["iss", "sub", "aud", "exp", "iat", "nonce"]},
            )
            presenter = claims.get("azp", claims["aud"])
            allowed_presenters = (
                self.settings.google_android_client_ids if client is Client.ANDROID else ()
            )
            if not isinstance(claims["aud"], str) or (
                presenter != claims["aud"] and presenter not in allowed_presenters
            ):
                raise InvalidCredential
            if any(type(claims[name]) is not int for name in ("iat", "exp")) or (
                not claims["iat"] < claims["exp"]
                or ("nbf" in claims and type(claims["nbf"]) is not int)
            ):
                raise InvalidCredential
            subject, nonce = claims["sub"], claims["nonce"]
            if not re.fullmatch(r"[!-~]{1,255}", subject) or not isinstance(nonce, str):
                raise InvalidCredential
        except (jwt.InvalidTokenError, ValueError, TypeError, OverflowError):
            raise InvalidCredential from None
        verified = claims.get("email_verified")
        email_verified = verified is True or verified == "true"
        return GoogleIdentity(
            issuer=GOOGLE_ISSUER,
            subject=subject,
            nonce=nonce,
            email=_profile_field(claims.get("email"), 320) if email_verified else None,
            display_name=_profile_field(claims.get("name"), 200),
            picture_url=_picture(claims.get("picture")),
        )
