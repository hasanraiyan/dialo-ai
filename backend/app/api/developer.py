import secrets
from datetime import UTC, datetime, timedelta
from typing import Annotated, Literal
from uuid import UUID

from fastapi import APIRouter, Depends, HTTPException, Request, Response
from pydantic import BaseModel, ConfigDict, Field, StringConstraints
from sqlalchemy import delete, select
from sqlalchemy.dialects.postgresql import insert

from app.auth.http import Auth, Current, Db, check_transport, no_store
from app.auth.service import Principal
from app.auth.types import Client
from app.core.identifiers import new_uuid7
from app.developer.models import DeveloperApiKey, DeveloperProject, ProjectDeviceGrant
from app.developer.security import granted_device, key_digest
from app.gateway.models import Device

router = APIRouter(prefix="/api/v1/projects", tags=["developer projects"])
Name = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=120)]
Scope = Literal["devices:read", "calls:create", "calls:read", "calls:control"]


class ProjectInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: Name


class ProjectOut(ProjectInput):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    created_at: datetime


class ApiKeyInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: Name
    scopes: set[Scope] = Field(min_length=1, max_length=4)
    device_id: UUID | None = None
    expires_in_days: int = Field(default=90, ge=1, le=365)


class ApiKeyOut(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: UUID
    name: str
    scopes: list[Scope]
    device_id: UUID | None
    created_at: datetime
    expires_at: datetime
    revoked_at: datetime | None
    last_used_at: datetime | None


class IssuedApiKey(ApiKeyOut):
    secret: str


def managing_account(request: Request, account: Current, auth: Auth) -> Principal:
    if request.method not in {"GET", "HEAD"}:
        check_transport(request, auth, Client(account.session.client))
    return account


Manager = Annotated[Principal, Depends(managing_account)]


async def owned_project(project_id: UUID, account: Manager, db: Db) -> DeveloperProject:
    project = await db.scalar(
        select(DeveloperProject).where(
            DeveloperProject.id == project_id, DeveloperProject.owner_id == account.user.id
        )
    )
    if project is None:
        raise HTTPException(404, "Project not found")
    return project


Project = Annotated[DeveloperProject, Depends(owned_project)]


@router.post("", status_code=201)
async def create_project(payload: ProjectInput, account: Manager, db: Db) -> ProjectOut:
    project = DeveloperProject(
        id=new_uuid7(), owner_id=account.user.id, name=payload.name, created_at=datetime.now(UTC)
    )
    db.add(project)
    await db.commit()
    return ProjectOut.model_validate(project)


@router.get("")
async def list_projects(account: Manager, db: Db) -> list[ProjectOut]:
    projects = await db.scalars(
        select(DeveloperProject)
        .where(DeveloperProject.owner_id == account.user.id)
        .order_by(DeveloperProject.id)
    )
    return [ProjectOut.model_validate(project) for project in projects]


@router.put("/{project_id}/devices/{device_id}", status_code=204)
async def grant_device(device_id: UUID, project: Project, db: Db) -> None:
    device = await db.scalar(
        select(Device.id).where(
            Device.id == device_id, Device.user_id == project.owner_id, Device.revoked_at.is_(None)
        )
    )
    if device is None:
        raise HTTPException(404, "Device not found")
    await db.execute(
        insert(ProjectDeviceGrant)
        .values(project_id=project.id, device_id=device_id)
        .on_conflict_do_nothing()
    )
    await db.commit()


@router.delete("/{project_id}/devices/{device_id}", status_code=204)
async def revoke_device_grant(device_id: UUID, project: Project, db: Db) -> None:
    await db.execute(
        delete(ProjectDeviceGrant).where(
            ProjectDeviceGrant.project_id == project.id, ProjectDeviceGrant.device_id == device_id
        )
    )
    await db.commit()


def issue_key(project: DeveloperProject, payload: ApiKeyInput) -> tuple[DeveloperApiKey, str]:
    key_id = new_uuid7()
    secret = f"dialo_live_{key_id.hex}_{secrets.token_urlsafe(32)}"
    now = datetime.now(UTC)
    return DeveloperApiKey(
        id=key_id,
        project_id=project.id,
        name=payload.name,
        scopes=sorted(payload.scopes),
        device_id=payload.device_id,
        secret_digest=key_digest(secret),
        created_at=now,
        expires_at=now + timedelta(days=payload.expires_in_days),
    ), secret


@router.post("/{project_id}/api-keys", status_code=201)
async def create_key(
    payload: ApiKeyInput, project: Project, db: Db, response: Response
) -> IssuedApiKey:
    if payload.device_id is not None:
        await granted_device(db, project, payload.device_id)
    key, secret = issue_key(project, payload)
    db.add(key)
    await db.commit()
    no_store(response)
    return IssuedApiKey(**ApiKeyOut.model_validate(key).model_dump(), secret=secret)


@router.get("/{project_id}/api-keys")
async def list_keys(project: Project, db: Db, response: Response) -> list[ApiKeyOut]:
    keys = await db.scalars(
        select(DeveloperApiKey)
        .where(DeveloperApiKey.project_id == project.id)
        .order_by(DeveloperApiKey.id)
    )
    no_store(response)
    return [ApiKeyOut.model_validate(key) for key in keys]


@router.delete("/{project_id}/api-keys/{key_id}", status_code=204)
async def revoke_key(key_id: UUID, project: Project, db: Db) -> None:
    key = await db.scalar(
        select(DeveloperApiKey)
        .where(DeveloperApiKey.id == key_id, DeveloperApiKey.project_id == project.id)
        .with_for_update()
    )
    if key is None:
        raise HTTPException(404, "API key not found")
    if key.revoked_at is None:
        key.revoked_at = datetime.now(UTC)
    await db.commit()


@router.post("/{project_id}/api-keys/{key_id}/rotate", status_code=201)
async def rotate_key(key_id: UUID, project: Project, db: Db, response: Response) -> IssuedApiKey:
    now = datetime.now(UTC)
    old = await db.scalar(
        select(DeveloperApiKey)
        .where(
            DeveloperApiKey.id == key_id,
            DeveloperApiKey.project_id == project.id,
            DeveloperApiKey.revoked_at.is_(None),
            DeveloperApiKey.expires_at > now,
        )
        .with_for_update()
    )
    if old is None:
        raise HTTPException(404, "Active API key not found")
    if old.device_id is not None:
        await granted_device(db, project, old.device_id)
    replacement, secret = issue_key(
        project,
        ApiKeyInput.model_validate(
            {"name": old.name, "scopes": old.scopes, "device_id": old.device_id}
        ),
    )
    replacement.expires_at = old.expires_at
    old.revoked_at = now
    db.add(replacement)
    await db.commit()
    no_store(response)
    return IssuedApiKey(**ApiKeyOut.model_validate(replacement).model_dump(), secret=secret)
