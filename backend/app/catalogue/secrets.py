import re
import struct
from secrets import token_bytes
from typing import Protocol
from uuid import UUID

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from pydantic import SecretStr
from sqlalchemy import delete, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.catalogue.models import ProviderCredential, ProviderSecret

_KEY = re.compile(r"[!-~]{1,4096}")
_REFERENCE = re.compile(r"dialo-db:v1:([0-9a-f]{32}):([1-9][0-9]{0,9})")
_SCHEMA_VERSION = 1
_MAX_VERSION = 2_147_483_647
_AAD_PREFIX = b"dialo-provider-secret\x00"


class CredentialUnavailable(Exception):
    def __init__(self) -> None:
        super().__init__("Provider credential unavailable.")


def valid_key(key: SecretStr) -> SecretStr:
    if not _KEY.fullmatch(key.get_secret_value()):
        raise CredentialUnavailable()
    return key


class SecretStore(Protocol):
    async def create(self, db: AsyncSession, credential_id: UUID, key: SecretStr) -> str: ...
    async def rotate(
        self, db: AsyncSession, reference: str, credential_id: UUID, key: SecretStr
    ) -> str: ...
    async def access(self, db: AsyncSession, reference: str, credential_id: UUID) -> SecretStr: ...
    async def destroy(self, db: AsyncSession, reference: str, credential_id: UUID) -> None: ...
    async def remove(self, db: AsyncSession, credential_id: UUID) -> None: ...


class MemorySecrets:
    """Isolated test storage. Values are lost when this instance is discarded."""

    def __init__(self) -> None:
        self.values: dict[str, SecretStr] = {}
        self.versions: dict[UUID, int] = {}

    async def create(self, db: AsyncSession, credential_id: UUID, key: SecretStr) -> str:
        del db
        value = valid_key(key)
        if credential_id in self.versions:
            raise CredentialUnavailable()
        self.versions[credential_id] = 1
        reference = f"local/{credential_id}/versions/1"
        self.values[reference] = value
        return reference

    async def rotate(
        self, db: AsyncSession, reference: str, credential_id: UUID, key: SecretStr
    ) -> str:
        del db
        if not reference.startswith(f"local/{credential_id}/versions/"):
            raise CredentialUnavailable()
        if credential_id not in self.versions:
            raise CredentialUnavailable()
        value = valid_key(key)
        self.versions[credential_id] += 1
        version = f"local/{credential_id}/versions/{self.versions[credential_id]}"
        self.values[version] = value
        return version

    async def access(self, db: AsyncSession, reference: str, credential_id: UUID) -> SecretStr:
        del db
        if not reference.startswith(f"local/{credential_id}/versions/"):
            raise CredentialUnavailable()
        if reference not in self.values:
            raise CredentialUnavailable()
        return self.values[reference]

    async def destroy(self, db: AsyncSession, reference: str, credential_id: UUID) -> None:
        del db
        if not reference.startswith(f"local/{credential_id}/versions/"):
            raise CredentialUnavailable()
        self.values.pop(reference, None)

    async def remove(self, db: AsyncSession, credential_id: UUID) -> None:
        del db
        prefix = f"local/{credential_id}/versions/"
        for reference in tuple(self.values):
            if reference.startswith(prefix):
                self.values.pop(reference)
        self.versions.pop(credential_id, None)


class PostgresSecrets:
    """AES-256-GCM credentials stored in the private PostgreSQL schema."""

    def __init__(self, active_key_version: int, keys: dict[int, bytes]) -> None:
        if (
            not isinstance(active_key_version, int)
            or active_key_version <= 0
            or active_key_version > _MAX_VERSION
            or active_key_version not in keys
            or any(
                not isinstance(version, int)
                or version <= 0
                or version > _MAX_VERSION
                or not isinstance(key, bytes)
                or len(key) != 32
                for version, key in keys.items()
            )
        ):
            raise ValueError("Provider credential encryption configuration is invalid.")
        self.active_key_version = active_key_version
        self.keys = dict(keys)

    @staticmethod
    def _aad(credential_id: UUID, credential_version: int, key_version: int) -> bytes:
        if not 1 <= credential_version <= _MAX_VERSION or not 1 <= key_version <= _MAX_VERSION:
            raise CredentialUnavailable()
        return _AAD_PREFIX + struct.pack(
            ">I16sII",
            _SCHEMA_VERSION,
            credential_id.bytes,
            credential_version,
            key_version,
        )

    @staticmethod
    def _reference(credential_id: UUID, version: int) -> str:
        if not 1 <= version <= _MAX_VERSION:
            raise CredentialUnavailable()
        return f"dialo-db:v1:{credential_id.hex}:{version}"

    @staticmethod
    def _parse(reference: str, credential_id: UUID) -> int:
        match = _REFERENCE.fullmatch(reference)
        if match is None or match.group(1) != credential_id.hex:
            raise CredentialUnavailable()
        try:
            version = int(match.group(2))
        except ValueError:
            raise CredentialUnavailable() from None
        if not 1 <= version <= _MAX_VERSION:
            raise CredentialUnavailable()
        return version

    async def _locked_credential(self, db: AsyncSession, credential_id: UUID) -> None:
        row = await db.scalar(
            select(ProviderCredential.id)
            .where(ProviderCredential.id == credential_id)
            .with_for_update()
        )
        if row is None:
            raise CredentialUnavailable()

    async def create(self, db: AsyncSession, credential_id: UUID, key: SecretStr) -> str:
        await self._locked_credential(db, credential_id)
        return await self._insert(db, credential_id, 1, key)

    async def rotate(
        self, db: AsyncSession, reference: str, credential_id: UUID, key: SecretStr
    ) -> str:
        self._parse(reference, credential_id)
        await self._locked_credential(db, credential_id)
        current = await db.scalar(
            select(ProviderSecret.reference).where(
                ProviderSecret.reference == reference,
                ProviderSecret.credential_id == credential_id,
            )
        )
        if current is None:
            raise CredentialUnavailable()
        latest = await db.scalar(
            select(func.max(ProviderSecret.credential_version)).where(
                ProviderSecret.credential_id == credential_id
            )
        )
        return await self._insert(db, credential_id, (latest or 0) + 1, key)

    async def _insert(
        self, db: AsyncSession, credential_id: UUID, version: int, key: SecretStr
    ) -> str:
        value = valid_key(key).get_secret_value().encode("ascii")
        key_version = self.active_key_version
        nonce = token_bytes(12)
        reference = self._reference(credential_id, version)
        try:
            ciphertext = AESGCM(self.keys[key_version]).encrypt(
                nonce, value, self._aad(credential_id, version, key_version)
            )
        except (KeyError, ValueError):
            raise CredentialUnavailable() from None
        db.add(
            ProviderSecret(
                reference=reference,
                credential_id=credential_id,
                credential_version=version,
                encryption_schema_version=_SCHEMA_VERSION,
                key_version=key_version,
                nonce=nonce,
                ciphertext=ciphertext,
            )
        )
        await db.flush()
        return reference

    async def access(self, db: AsyncSession, reference: str, credential_id: UUID) -> SecretStr:
        version = self._parse(reference, credential_id)
        record = await db.get(ProviderSecret, reference)
        if record is None:
            raise CredentialUnavailable()
        return SecretStr(self._decrypt_record(record, credential_id, version))

    def _decrypt_record(self, record: ProviderSecret, credential_id: UUID, version: int) -> str:
        if (
            record.credential_id != credential_id
            or record.credential_version != version
            or record.encryption_schema_version != _SCHEMA_VERSION
            or not isinstance(record.key_version, int)
            or record.key_version not in self.keys
            or not isinstance(record.nonce, bytes)
            or len(record.nonce) != 12
            or not isinstance(record.ciphertext, bytes)
            or len(record.ciphertext) < 17
        ):
            raise CredentialUnavailable()
        try:
            value = (
                AESGCM(self.keys[record.key_version])
                .decrypt(
                    record.nonce,
                    record.ciphertext,
                    self._aad(credential_id, version, record.key_version),
                )
                .decode("ascii")
            )
            return valid_key(SecretStr(value)).get_secret_value()
        except (InvalidTag, UnicodeDecodeError, ValueError):
            raise CredentialUnavailable() from None

    async def reencrypt_all(self, db: AsyncSession) -> int:
        await db.scalars(
            select(ProviderCredential.id).order_by(ProviderCredential.id).with_for_update()
        )
        records = list(
            await db.scalars(
                select(ProviderSecret)
                .order_by(ProviderSecret.credential_id, ProviderSecret.credential_version)
                .with_for_update()
            )
        )
        reencrypted = 0
        for record in records:
            version = self._parse(record.reference, record.credential_id)
            value = self._decrypt_record(record, record.credential_id, version).encode("ascii")
            if record.key_version == self.active_key_version:
                continue
            nonce = token_bytes(12)
            record.ciphertext = AESGCM(self.keys[self.active_key_version]).encrypt(
                nonce,
                value,
                self._aad(record.credential_id, version, self.active_key_version),
            )
            record.nonce = nonce
            record.key_version = self.active_key_version
            if self._decrypt_record(record, record.credential_id, version).encode("ascii") != value:
                raise CredentialUnavailable()
            reencrypted += 1
        await db.flush()
        remaining = await db.scalar(
            select(func.count())
            .select_from(ProviderSecret)
            .where(ProviderSecret.key_version != self.active_key_version)
        )
        if remaining:
            raise CredentialUnavailable()
        return reencrypted

    async def destroy(self, db: AsyncSession, reference: str, credential_id: UUID) -> None:
        version = self._parse(reference, credential_id)
        result = await db.execute(
            delete(ProviderSecret)
            .where(
                ProviderSecret.reference == reference,
                ProviderSecret.credential_id == credential_id,
                ProviderSecret.credential_version == version,
            )
            .returning(ProviderSecret.reference)
        )
        if result.scalar_one_or_none() is None:
            raise CredentialUnavailable()

    async def remove(self, db: AsyncSession, credential_id: UUID) -> None:
        await db.execute(
            delete(ProviderSecret).where(ProviderSecret.credential_id == credential_id)
        )
