from datetime import UTC, datetime
from hashlib import sha256
from hmac import compare_digest
from typing import Annotated
from uuid import UUID

from fastapi import Depends, HTTPException, Request, Security
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.http import Db
from app.auth.models import User
from app.developer.models import DeveloperApiKey, DeveloperProject, ProjectDeviceGrant
from app.gateway.models import Device


def key_digest(value: str) -> bytes:
    return sha256(value.encode("ascii")).digest()


async def developer_key(
    request: Request,
    db: Db,
    credentials: Annotated[
        HTTPAuthorizationCredentials | None,
        Security(HTTPBearer(auto_error=False, scheme_name="DeveloperApiKey")),
    ],
) -> tuple[DeveloperApiKey, DeveloperProject]:
    invalid = HTTPException(
        401, headers={"WWW-Authenticate": "Bearer", "Cache-Control": "no-store"}
    )
    headers = request.headers.getlist("authorization")
    if credentials is None or len(headers) != 1:
        raise invalid
    scheme, _, token = headers[0].partition(" ")
    prefix, separator, secret = token.removeprefix("dialo_live_").partition("_")
    if (
        scheme.lower() != "bearer"
        or not token.startswith("dialo_live_")
        or not separator
        or len(prefix) != 32
        or len(secret) != 43
        or not token.isascii()
    ):
        raise invalid
    try:
        key_id = UUID(hex=prefix)
    except ValueError:
        raise invalid from None

    now = datetime.now(UTC)
    result = await db.execute(
        select(DeveloperApiKey, DeveloperProject)
        .join(DeveloperProject, DeveloperApiKey.project_id == DeveloperProject.id)
        .join(User, User.id == DeveloperProject.owner_id)
        .where(
            DeveloperApiKey.id == key_id,
            DeveloperApiKey.revoked_at.is_(None),
            DeveloperApiKey.expires_at > now,
            User.status == "active",
        )
        .with_for_update(of=DeveloperApiKey)
    )
    row = result.one_or_none()
    if row is None or not compare_digest(row[0].secret_digest, key_digest(token)):
        raise invalid
    key, project = row
    key.last_used_at = now
    await db.commit()
    return key, project


VoiceIdentity = tuple[DeveloperApiKey, DeveloperProject]
VoicePrincipal = Annotated[VoiceIdentity, Depends(developer_key)]


async def granted_device(db: AsyncSession, project: DeveloperProject, device_id: UUID) -> Device:
    device = await db.scalar(
        select(Device)
        .join(ProjectDeviceGrant, ProjectDeviceGrant.device_id == Device.id)
        .where(
            ProjectDeviceGrant.project_id == project.id,
            Device.id == device_id,
            Device.user_id == project.owner_id,
            Device.revoked_at.is_(None),
        )
    )
    if device is None:
        raise HTTPException(404, "Device not found")
    return device
