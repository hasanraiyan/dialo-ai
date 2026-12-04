import hmac
import re
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from secrets import token_urlsafe
from typing import Protocol
from uuid import UUID

from pydantic import SecretStr
from sqlalchemy import delete, select, update
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.accounts import AccountHooks, register_or_load
from app.auth.models import DeviceSession, RefreshCredential, UsedChallenge, User
from app.auth.tokens import REFRESH_PATTERN, Tokens, digest
from app.auth.types import (
    AccessIdentity,
    AccountStatus,
    Client,
    GoogleIdentity,
    InvalidCredential,
    Purpose,
    Role,
)
from app.control.models import RuntimeConfig
from app.core.identifiers import new_uuid7


class IdentityVerifier(Protocol):
    async def verify(self, token: str, client: Client) -> GoogleIdentity: ...


@dataclass(frozen=True)
class Principal:
    user: User
    session: DeviceSession

    @property
    def identity(self) -> AccessIdentity:
        return AccessIdentity(self.user.id, self.session.id)


@dataclass(frozen=True)
class TokenPair:
    session_id: UUID
    access_token: SecretStr
    refresh_token: SecretStr
    expires_in: int
    refresh_expires_at: datetime


def _usable(session: DeviceSession, now: datetime) -> bool:
    return session.revoked_at is None and session.expires_at > now


async def lock_active_principal(
    db: AsyncSession,
    identity: AccessIdentity,
    *,
    read: bool = False,
) -> Principal:
    # Lock the account first, then its session.
    lock = {"read": True} if read else True
    user = await db.get(User, identity.user_id, with_for_update=lock, populate_existing=True)
    if user is None or user.status != AccountStatus.ACTIVE:
        raise InvalidCredential
    session = await db.get(
        DeviceSession,
        identity.session_id,
        with_for_update=lock,
        populate_existing=True,
    )
    if session is None or session.user_id != user.id or not _usable(session, datetime.now(UTC)):
        raise InvalidCredential
    return Principal(user, session)


class AuthService:
    def __init__(self, tokens: Tokens, google: IdentityVerifier, hooks: AccountHooks) -> None:
        self.tokens = tokens
        self.google = google
        self.hooks = hooks

    async def _consume_challenge(
        self,
        db: AsyncSession,
        nonce: str,
        client: Client,
        purpose: Purpose,
        session_id: UUID | None = None,
    ) -> None:
        expires = self.tokens.challenge_expiry(nonce, client, purpose, session_id)
        # Issuance is stateless. Only verified exchanges write a replay marker.
        consumed = await db.scalar(
            insert(UsedChallenge)
            .values(nonce_digest=digest(nonce), expires_at=expires)
            .on_conflict_do_nothing()
            .returning(UsedChallenge.nonce_digest)
        )
        now = datetime.now(UTC)
        if consumed is None or expires <= now:
            raise InvalidCredential
        stale = (
            select(UsedChallenge.nonce_digest)
            .where(UsedChallenge.expires_at < now - timedelta(minutes=1))
            .order_by(UsedChallenge.expires_at)
            .limit(50)
            .with_for_update(skip_locked=True)
        )
        await db.execute(delete(UsedChallenge).where(UsedChallenge.nonce_digest.in_(stale)))

    def _issue(self, db: AsyncSession, session: DeviceSession, now: datetime) -> TokenPair:
        refresh_token = token_urlsafe(32)
        expiry = min(
            now + timedelta(seconds=self.tokens.settings.access_seconds), session.expires_at
        )
        expires_in = int(expiry.timestamp()) - int(now.timestamp())
        if expires_in <= 0:
            raise InvalidCredential
        access = AccessIdentity(session.user_id, session.id)
        db.add(
            RefreshCredential(
                token_digest=digest(refresh_token),
                session_id=session.id,
                issued_at=session.last_activity_at,
            )
        )
        return TokenPair(
            session_id=session.id,
            access_token=SecretStr(self.tokens.access(access, now, expiry)),
            refresh_token=SecretStr(refresh_token),
            expires_in=expires_in,
            refresh_expires_at=session.expires_at,
        )

    async def sign_in(
        self, db: AsyncSession, token: str, client: Client, device_label: str | None
    ) -> TokenPair:
        identity = await self.google.verify(token, client)
        subject = self.tokens.google_subject(identity.issuer, identity.subject)
        async with db.begin():
            await self._consume_challenge(db, identity.nonce, client, Purpose.SIGN_IN)
            now = datetime.now(UTC)
            user, created = await register_or_load(db, identity, subject, now)
            if created:
                await self.hooks.initialize(db, user.id)
            session = DeviceSession(
                id=new_uuid7(),
                user_id=user.id,
                client=client,
                device_label=device_label,
                created_at=now,
                last_activity_at=now,
                expires_at=now + timedelta(days=self.tokens.settings.refresh_days),
            )
            db.add(session)
            await db.flush()
            return self._issue(db, session, now)

    async def authenticate(self, db: AsyncSession, token: str) -> Principal:
        return await self.authenticate_identity(db, self.tokens.verify_access(token))

    async def authenticate_identity(self, db: AsyncSession, identity: AccessIdentity) -> Principal:
        async with db.begin():
            row = (
                await db.execute(
                    select(User, DeviceSession)
                    .join(DeviceSession, DeviceSession.user_id == User.id)
                    .where(User.id == identity.user_id, DeviceSession.id == identity.session_id)
                )
            ).one_or_none()
            if row is None:
                raise InvalidCredential
            user, session = row
            if user.status != AccountStatus.ACTIVE or not _usable(session, datetime.now(UTC)):
                raise InvalidCredential
            return Principal(user, session)

    async def refresh(self, db: AsyncSession, token: str, client: Client) -> TokenPair:
        if not re.fullmatch(REFRESH_PATTERN, token):
            raise InvalidCredential
        token_digest = digest(token)
        async with db.begin():
            owner = (
                await db.execute(
                    select(DeviceSession.user_id, RefreshCredential.session_id)
                    .join(RefreshCredential, RefreshCredential.session_id == DeviceSession.id)
                    .where(RefreshCredential.token_digest == token_digest)
                )
            ).one_or_none()
            if owner is None:
                raise InvalidCredential
            principal = await lock_active_principal(db, AccessIdentity(*owner))
            session = principal.session
            if session.client != client:
                raise InvalidCredential
            # Read again after acquiring the locks so a concurrent rotation is visible.
            credential = await db.get(RefreshCredential, token_digest, populate_existing=True)
            if credential is None:
                raise InvalidCredential
            now = datetime.now(UTC)
            if credential.used_at is None:
                session.last_activity_at = max(now, credential.issued_at)
                credential.used_at = session.last_activity_at
                await db.flush()
                return self._issue(db, session, now)
            session.revoked_at = now
            session.revocation_reason = "replay"
        # Raising inside the transaction would undo the replay revocation.
        raise InvalidCredential

    async def list_sessions(
        self, db: AsyncSession, user_id: UUID, limit: int, offset: int
    ) -> Sequence[DeviceSession]:
        async with db.begin():
            sessions = await db.scalars(
                select(DeviceSession)
                .where(DeviceSession.user_id == user_id)
                .order_by(DeviceSession.created_at.desc(), DeviceSession.id.desc())
                .limit(limit)
                .offset(offset)
            )
            return sessions.all()

    async def revoke(self, db: AsyncSession, access: AccessIdentity, target: UUID | None) -> bool:
        async with db.begin():
            principal = await lock_active_principal(db, access)
            session = principal.session
            if target is not None and target != session.id:
                other = await db.scalar(
                    select(DeviceSession)
                    .where(DeviceSession.id == target, DeviceSession.user_id == principal.user.id)
                    .with_for_update()
                )
                if other is None:
                    return False
                session = other
            if session.revoked_at is None:
                session.revoked_at = datetime.now(UTC)
                session.revocation_reason = "logout" if target is None else "owner"
            return True

    async def delete_account(
        self, db: AsyncSession, access: AccessIdentity, client: Client, google_token: str
    ) -> None:
        proof = await self.google.verify(google_token, client)
        subject = self.tokens.google_subject(proof.issuer, proof.subject)
        async with db.begin():
            await db.get(RuntimeConfig, 1, with_for_update=True)
            principal = await lock_active_principal(db, access)
            user = principal.user
            if (
                principal.session.client != client
                or user.google_issuer != proof.issuer
                or not hmac.compare_digest(user.google_subject_digest, subject)
            ):
                raise InvalidCredential
            await self._consume_challenge(
                db, proof.nonce, client, Purpose.DELETE_ACCOUNT, principal.session.id
            )
            if (
                user.role == Role.SUPER_ADMIN
                and await db.scalar(
                    select(User.id)
                    .where(
                        User.id != user.id,
                        User.role == Role.SUPER_ADMIN,
                        User.status == AccountStatus.ACTIVE,
                    )
                    .limit(1)
                )
                is None
            ):
                raise InvalidCredential
            now = datetime.now(UTC)
            user.status = AccountStatus.DELETED
            user.deleted_at = now
            user.role = Role.USER
            user.email = user.display_name = user.picture_url = None
            await db.execute(
                update(DeviceSession)
                .where(DeviceSession.user_id == user.id, DeviceSession.revoked_at.is_(None))
                .values(revoked_at=now, revocation_reason="account_deleted")
            )
            await db.execute(
                update(DeviceSession)
                .where(DeviceSession.user_id == user.id)
                .values(device_label=None)
            )
            await db.execute(
                delete(RefreshCredential).where(
                    RefreshCredential.session_id.in_(
                        select(DeviceSession.id).where(DeviceSession.user_id == user.id)
                    )
                )
            )
            await self.hooks.erase(db, user.id)
