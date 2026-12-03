from datetime import datetime
from uuid import UUID

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.models import User
from app.auth.types import AccountStatus, GoogleIdentity, InvalidCredential


class AccountHooks:
    """Phase integration points. Implementations use the supplied transaction without committing."""

    async def initialize(self, db: AsyncSession, user_id: UUID) -> None:
        """Phase 4 will initialize the wallet and record its idempotent starter grant here."""

    async def erase(self, db: AsyncSession, user_id: UUID) -> None:
        """Erase additional account-owned records within the account deletion transaction."""


async def register_or_load(
    db: AsyncSession, identity: GoogleIdentity, subject_digest: bytes, now: datetime
) -> tuple[User, bool]:
    created = await db.scalar(
        insert(User)
        .values(
            google_issuer=identity.issuer,
            google_subject_digest=subject_digest,
            created_at=now,
        )
        .on_conflict_do_nothing(constraint="uq_users_google_identity")
        .returning(User.id)
    )
    user = await db.scalar(
        select(User)
        .where(User.google_issuer == identity.issuer, User.google_subject_digest == subject_digest)
        .with_for_update()
    )
    if user is None or user.status != AccountStatus.ACTIVE:
        raise InvalidCredential
    user.email = identity.email
    user.display_name = identity.display_name
    user.picture_url = identity.picture_url
    return user, created is not None
