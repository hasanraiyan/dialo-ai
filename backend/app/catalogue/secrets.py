import asyncio
import base64
import binascii
import logging
import re
from time import monotonic
from typing import Any, Protocol
from uuid import UUID

import httpx
from pydantic import SecretStr

_KEY = re.compile(r"[!-~]{1,4096}")
_VERSION = re.compile(r"[1-9][0-9]{0,19}")
_LOG = logging.getLogger(__name__)


class CredentialUnavailable(Exception):
    def __init__(self) -> None:
        super().__init__("Provider credential unavailable.")


def valid_key(key: SecretStr) -> SecretStr:
    if not _KEY.fullmatch(key.get_secret_value()):
        raise CredentialUnavailable()
    return key


class SecretStore(Protocol):
    async def create(self, credential_id: UUID, key: SecretStr) -> str: ...
    async def rotate(self, reference: str, key: SecretStr) -> str: ...
    async def access(self, reference: str) -> SecretStr: ...
    async def destroy(self, reference: str) -> None: ...
    async def remove(self, reference: str) -> None: ...


class MemorySecrets:
    """Process-local development storage. Restart and re-onboard local keys."""

    def __init__(self) -> None:
        self.values: dict[str, SecretStr] = {}
        self.versions: dict[str, int] = {}

    async def create(self, credential_id: UUID, key: SecretStr) -> str:
        prefix = f"local/{credential_id}/versions/"
        self.versions[prefix] = 0
        return await self.rotate(prefix + "0", key)

    async def rotate(self, reference: str, key: SecretStr) -> str:
        prefix = reference.rsplit("/", 1)[0] + "/"
        if prefix not in self.versions:
            raise CredentialUnavailable()
        value = valid_key(key)
        self.versions[prefix] += 1
        version = f"{prefix}{self.versions[prefix]}"
        self.values[version] = value
        return version

    async def access(self, reference: str) -> SecretStr:
        if reference not in self.values:
            raise CredentialUnavailable()
        return self.values[reference]

    async def destroy(self, reference: str) -> None:
        self.values.pop(reference, None)

    async def remove(self, reference: str) -> None:
        prefix = reference.rsplit("/", 1)[0] + "/"
        for name in tuple(self.values):
            if name.startswith(prefix):
                self.values.pop(name)
        self.versions.pop(prefix, None)


class GoogleSecrets:
    """Secret Manager REST API using the Cloud Run runtime service identity."""

    _metadata = "http://169.254.169.254/computeMetadata/v1/instance/service-accounts/default/token"
    _api = "https://secretmanager.googleapis.com/v1/"
    _secret = re.compile(r"dialo-provider-[0-9a-f]{32}")

    def __init__(self, http: httpx.AsyncClient, project: str | None) -> None:
        self.http = http
        self.project = project
        self.token: SecretStr | None = None
        self.expires = 0.0
        self.lock = asyncio.Lock()

    async def _token(self) -> str:
        async with self.lock:
            if self.token is None or monotonic() >= self.expires:
                response = await self._request(
                    "GET", self._metadata, headers={"Metadata-Flavor": "Google"}
                )
                if response.headers.get("Metadata-Flavor") != "Google":
                    raise CredentialUnavailable()
                try:
                    data = response.json()
                    expires = max(0, min(int(data["expires_in"]), 3600) - 60)
                    self.token = valid_key(SecretStr(data["access_token"]))
                    self.expires = monotonic() + expires
                except (TypeError, ValueError, KeyError, RecursionError, AttributeError):
                    raise CredentialUnavailable() from None
            return self.token.get_secret_value()

    async def _request(self, method: str, url: str, **kwargs: Any) -> httpx.Response:
        try:
            async with (
                asyncio.timeout(5),
                self.http.stream(method, url, follow_redirects=False, **kwargs) as response,
            ):
                if not (200 <= response.status_code < 300) and not (
                    method == "DELETE" and response.status_code == 404
                ):
                    raise CredentialUnavailable()
                body = bytearray()
                async for chunk in response.aiter_bytes():
                    if len(body) + len(chunk) > 65536:
                        raise CredentialUnavailable()
                    body.extend(chunk)
                return httpx.Response(
                    response.status_code, headers=response.headers, content=bytes(body)
                )
        except (httpx.HTTPError, TimeoutError):
            raise CredentialUnavailable() from None

    async def _call(self, method: str, path: str, **kwargs: Any) -> httpx.Response:
        if self.project is None:
            raise CredentialUnavailable()
        return await self._request(
            method,
            self._api + path,
            headers={"Authorization": f"Bearer {await self._token()}"},
            **kwargs,
        )

    def _parent(self, reference: str) -> str:
        prefix = f"projects/{self.project}/secrets/"
        secret = reference.removeprefix(prefix).split("/")
        if (
            not reference.startswith(prefix)
            or len(secret) != 3
            or not self._secret.fullmatch(secret[0])
            or secret[1] != "versions"
            or not _VERSION.fullmatch(secret[2])
        ):
            raise CredentialUnavailable()
        return prefix + secret[0]

    async def _add(self, parent: str, key: SecretStr) -> str:
        encoded = base64.b64encode(valid_key(key).get_secret_value().encode("ascii"))
        reply = await self._call(
            "POST", parent + ":addVersion", json={"payload": {"data": encoded.decode("ascii")}}
        )
        try:
            name = reply.json()["name"]
            if not isinstance(name, str):
                raise ValueError
            _, _, secret, marker, version = name.rsplit("/", 4)
            if secret != parent.rsplit("/", 1)[-1] or marker != "versions":
                raise ValueError
            if not _VERSION.fullmatch(version):
                raise ValueError
            return parent + "/versions/" + version
        except (AttributeError, KeyError, TypeError, ValueError, RecursionError):
            raise CredentialUnavailable() from None

    async def create(self, credential_id: UUID, key: SecretStr) -> str:
        name = f"dialo-provider-{credential_id.hex}"
        collection = f"projects/{self.project}/secrets"
        parent = collection + "/" + name
        await self._call(
            "POST",
            collection,
            params={"secretId": name},
            json={"replication": {"automatic": {}}, "labels": {"managed-by": "dialo"}},
        )
        try:
            return await self._add(parent, key)
        except (CredentialUnavailable, asyncio.CancelledError):
            try:
                await self._call("DELETE", parent)
            except CredentialUnavailable:
                _LOG.warning("provider_secret_cleanup_pending")
            raise

    async def rotate(self, reference: str, key: SecretStr) -> str:
        return await self._add(self._parent(reference), key)

    async def access(self, reference: str) -> SecretStr:
        self._parent(reference)
        reply = await self._call("GET", reference + ":access")
        try:
            data = base64.b64decode(reply.json()["payload"]["data"], validate=True).decode("ascii")
            return valid_key(SecretStr(data))
        except (binascii.Error, KeyError, TypeError, ValueError, RecursionError):
            raise CredentialUnavailable() from None

    async def destroy(self, reference: str) -> None:
        self._parent(reference)
        await self._call("POST", reference + ":destroy", json={})

    async def remove(self, reference: str) -> None:
        await self._call("DELETE", self._parent(reference))
