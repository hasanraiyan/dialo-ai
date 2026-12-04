import base64
from typing import cast
from uuid import UUID

import pytest
from pydantic import SecretStr
from sqlalchemy.ext.asyncio import AsyncSession

from app.catalogue.models import ProviderSecret
from app.catalogue.secrets import CredentialUnavailable, PostgresSecrets
from app.core.config import decode_provider_key

KEY = SecretStr("unit-test-provider-api-key")
CREDENTIAL = UUID("018f0000-0000-7000-8000-000000000001")
OTHER_CREDENTIAL = UUID("018f0000-0000-7000-8000-000000000002")
RAW_KEY = bytes(range(32))


class FakeSession:
    def __init__(self, credential_id: UUID) -> None:
        self.credential_id = credential_id
        self.records: dict[str, ProviderSecret] = {}

    async def scalar(self, statement: object) -> UUID:
        del statement
        return self.credential_id

    def add(self, record: ProviderSecret) -> None:
        self.records[record.reference] = record

    async def flush(self) -> None:
        return None

    async def get(self, model: type[ProviderSecret], reference: str) -> ProviderSecret | None:
        del model
        return self.records.get(reference)


@pytest.mark.parametrize(
    "value",
    [
        "invalid",
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
        base64.b64encode(b"short").decode(),
        base64.b64encode(bytes(33)).decode(),
    ],
)
def test_provider_encryption_keys_require_strict_base64_32_bytes(value: str) -> None:
    with pytest.raises(ValueError) as error:
        decode_provider_key(value)
    assert value not in str(error.value)


def test_provider_key_decodes_to_exactly_32_bytes() -> None:
    encoded = base64.b64encode(RAW_KEY).decode()
    assert decode_provider_key(encoded) == RAW_KEY


@pytest.mark.asyncio
async def test_aes_gcm_round_trip_unique_nonces_and_ciphertexts() -> None:
    store = PostgresSecrets(1, {1: RAW_KEY})
    session = FakeSession(CREDENTIAL)
    db = cast(AsyncSession, session)
    reference = await store.create(db, CREDENTIAL, KEY)
    record = session.records[reference]

    assert await store.access(db, reference, CREDENTIAL) == KEY
    other_session = FakeSession(OTHER_CREDENTIAL)
    other_reference = await store.create(cast(AsyncSession, other_session), OTHER_CREDENTIAL, KEY)
    other = other_session.records[other_reference]
    assert record.nonce != other.nonce
    assert record.ciphertext != other.ciphertext
    assert KEY.get_secret_value().encode() not in record.ciphertext


@pytest.mark.asyncio
@pytest.mark.parametrize("tamper", ["nonce", "ciphertext", "tag", "schema", "version", "key"])
async def test_encrypted_value_tampering_fails_closed_without_secret_leaks(tamper: str) -> None:
    store = PostgresSecrets(1, {1: RAW_KEY})
    session = FakeSession(CREDENTIAL)
    db = cast(AsyncSession, session)
    reference = await store.create(db, CREDENTIAL, KEY)
    record = session.records[reference]
    if tamper == "nonce":
        record.nonce = bytes([record.nonce[0] ^ 1]) + record.nonce[1:]
    elif tamper == "ciphertext":
        record.ciphertext = bytes([record.ciphertext[0] ^ 1]) + record.ciphertext[1:]
    elif tamper == "tag":
        record.ciphertext = record.ciphertext[:-1] + bytes([record.ciphertext[-1] ^ 1])
    elif tamper == "schema":
        record.encryption_schema_version = 99
    elif tamper == "version":
        record.credential_version = 2
    else:
        record.key_version = 9

    with pytest.raises(CredentialUnavailable) as error:
        await store.access(db, reference, CREDENTIAL)
    assert KEY.get_secret_value() not in str(error.value)


@pytest.mark.asyncio
async def test_wrong_credential_context_and_wrong_key_fail_closed() -> None:
    store = PostgresSecrets(1, {1: RAW_KEY})
    session = FakeSession(CREDENTIAL)
    db = cast(AsyncSession, session)
    reference = await store.create(db, CREDENTIAL, KEY)

    with pytest.raises(CredentialUnavailable):
        await store.access(db, reference, OTHER_CREDENTIAL)

    wrong_key_store = PostgresSecrets(1, {1: bytes(reversed(range(32)))})
    with pytest.raises(CredentialUnavailable):
        await wrong_key_store.access(db, reference, CREDENTIAL)


@pytest.mark.asyncio
async def test_key_rotation_reads_old_ciphertext_and_writes_with_active_version() -> None:
    old_store = PostgresSecrets(1, {1: RAW_KEY})
    session = FakeSession(CREDENTIAL)
    db = cast(AsyncSession, session)
    old_reference = await old_store.create(db, CREDENTIAL, KEY)

    new_key = bytes(reversed(range(32)))
    rotated_store = PostgresSecrets(2, {1: RAW_KEY, 2: new_key})
    assert await rotated_store.access(db, old_reference, CREDENTIAL) == KEY
    assert rotated_store.active_key_version == 2


@pytest.mark.asyncio
async def test_reference_format_is_strictly_bound_to_credential_and_value_version() -> None:
    store = PostgresSecrets(1, {1: RAW_KEY})
    session = FakeSession(CREDENTIAL)
    db = cast(AsyncSession, session)
    reference = await store.create(db, CREDENTIAL, KEY)
    forged = f"dialo-db:v1:{OTHER_CREDENTIAL.hex}:1"
    session.records[forged] = session.records[reference]

    with pytest.raises(CredentialUnavailable):
        await store.access(db, forged, OTHER_CREDENTIAL)
    for malformed in (reference.upper(), reference + "/", reference.replace(":1", ":01")):
        with pytest.raises(CredentialUnavailable):
            await store.access(db, malformed, CREDENTIAL)
