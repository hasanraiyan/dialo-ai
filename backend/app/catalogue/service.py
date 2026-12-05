import asyncio
from collections.abc import AsyncGenerator, Mapping
from contextlib import aclosing
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from re import fullmatch
from typing import TYPE_CHECKING
from uuid import NAMESPACE_DNS, UUID, uuid5

import httpx
from pydantic import SecretStr, TypeAdapter
from sqlalchemy import Select, exists, func, or_, select, update
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker
from sqlalchemy.orm import InstrumentedAttribute

from app.auth.service import Principal
from app.auth.types import Role
from app.catalogue.adapters import (
    Adapter,
    ChatEvent,
    ChatRequest,
    GeminiAdapter,
    HTTPChatAdapter,
    OpenAIAdapter,
    OpenAICompatibleAdapter,
    ProviderError,
)
from app.catalogue.models import Model, PricingVersion, Provider, ProviderCredential, ProviderSecret
from app.catalogue.schemas import (
    GEMINI_MODEL_PATTERN,
    Capability,
    ModelConfig,
    Price,
    PricingInput,
    ProviderConfig,
    PublicID,
    PublicModel,
    PublicPrice,
    RequestLimits,
    UsageUnit,
)
from app.catalogue.secrets import CredentialUnavailable, PostgresSecrets, SecretStore
from app.core.models import MODEL_ROLES, ROLE_BY_ID, ModelRoleConfig
from app.credits.models import RateWindow

if TYPE_CHECKING:
    from app.core.config import Settings

PROTOCOLS: dict[str, type[HTTPChatAdapter]] = {
    "openai": OpenAIAdapter,
    "openai-compatible": OpenAICompatibleAdapter,
    "gemini": GeminiAdapter,
}
_CHAT_RATES = {UsageUnit.INPUT_TOKEN, UsageUnit.OUTPUT_TOKEN}
_IMAGE_RATES = {UsageUnit.INPUT_TOKEN, UsageUnit.IMAGE_INPUT_TOKEN, UsageUnit.IMAGE_OUTPUT_TOKEN}
_LIVE_RATES = _CHAT_RATES | {UsageUnit.AUDIO_INPUT_TOKEN, UsageUnit.AUDIO_OUTPUT_TOKEN}
_ID = TypeAdapter(PublicID)
_OPERATORS = {Role.ADMIN, Role.SUPER_ADMIN}


class ModelUnavailable(Exception):
    pass


@dataclass(frozen=True, repr=False)
class SelectedCredential:
    id: UUID
    reference: str
    key: SecretStr

    async def report_failure(self, sessions: async_sessionmaker[AsyncSession], code: str) -> None:
        if self.reference.startswith("env:"):
            return
        seconds = {"rate_limited": 60, "credential_rejected": 300}.get(code)
        if seconds is None:
            return
        try:
            async with sessions.begin() as db:
                await db.execute(
                    update(ProviderCredential)
                    .where(
                        ProviderCredential.id == self.id,
                        ProviderCredential.secret_ref == self.reference,
                    )
                    .values(cooldown_until=datetime.now(UTC) + timedelta(seconds=seconds))
                )
        except (SQLAlchemyError, OSError, TimeoutError):
            # Health metadata is advisory. Accounting must still run.
            return


@dataclass(frozen=True)
class RoutingSnapshot:
    provider_id: str
    base_url: str | None
    live_url: str | None
    capabilities: tuple[str, ...]
    limits: tuple[tuple[str, int | None], ...]
    price_id: UUID

    @classmethod
    def capture(cls, model: Model, provider: Provider, price: PricingVersion) -> "RoutingSnapshot":
        return cls(
            provider.id,
            provider.base_url,
            provider.live_url,
            tuple(model.capabilities),
            tuple(sorted(model.limits.items())),
            price.id,
        )


def validate_availability(capabilities: set[str], limits: RequestLimits, rates: set[str]) -> None:
    required: set[UsageUnit] = set()
    if not capabilities or limits.max_output_tokens is None:
        raise ValueError("Available models require a capability and an output limit.")
    if Capability.CHAT in capabilities:
        required |= _CHAT_RATES
        if limits.max_input_tokens is None:
            raise ValueError("Chat models require an input limit.")
    if Capability.IMAGE in capabilities:
        required |= _IMAGE_RATES
    if Capability.IMAGE_EDIT in capabilities and limits.image_input_token_ceiling is None:
        raise ValueError("Image editing requires an image input token ceiling.")
    if Capability.LIVE in capabilities:
        required |= _LIVE_RATES
        if limits.max_input_tokens is None:
            raise ValueError("Live models require an input limit.")
    if not required.issubset(rates):
        raise ValueError("Pricing is missing required usage units.")


class Catalogue:
    def __init__(
        self,
        http: httpx.AsyncClient,
        secrets: SecretStore,
        adapters: Mapping[str, type[HTTPChatAdapter]] = PROTOCOLS,
        *,
        settings: "Settings | None" = None,
    ) -> None:
        self.adapters = dict(adapters)
        self.http = http
        self.secrets = secrets
        self.settings = settings
        self._ensured_roles: set[str] = set()

    def _role_bundle(
        self, role: ModelRoleConfig
    ) -> tuple[Model, Provider, PricingVersion, SecretStr] | None:
        if self.settings is None:
            return None
        base_url, api_key = self.settings.role_credentials(role.role)
        if not base_url or api_key is None or not api_key.get_secret_value().strip():
            return None
        if role.provider_type == "gemini":
            if base_url.startswith(("wss://", "ws://")):
                live_url: str | None = base_url
                http_base_url = base_url.replace("wss://", "https://", 1).replace(
                    "ws://", "http://", 1
                )
            else:
                http_base_url = base_url
                live_url = base_url.replace("https://", "wss://", 1).replace(
                    "http://", "ws://", 1
                )
        else:
            http_base_url = base_url
            live_url = None
        provider = Provider(
            id=role.provider_id,
            adapter=role.provider_type,
            display_name=role.display_name,
            base_url=http_base_url,
            live_url=live_url,
            endpoint_revision=1,
            enabled=True,
        )
        model = Model(
            id=role.id,
            provider_id=role.provider_id,
            upstream_id=role.model_name,
            display_name=role.display_name,
            capabilities=sorted(c.value for c in role.capabilities),
            limits=role.limits.model_dump(),
            enabled=True,
            published=True,
        )
        units: set[UsageUnit] = set()
        if Capability.CHAT in role.capabilities:
            units |= _CHAT_RATES
        if Capability.IMAGE in role.capabilities:
            units |= _IMAGE_RATES
        if Capability.LIVE in role.capabilities:
            units |= _LIVE_RATES
        zero_rate = Price(
            credits_per_unit=Decimal(0),
            provider_cost_usd=Decimal(0),
            markup_multiplier=Decimal(1),
        ).model_dump(mode="json")
        price = PricingVersion(
            id=uuid5(NAMESPACE_DNS, f"dialo.role.{role.id}"),
            model_id=role.id,
            version=1,
            effective_at=datetime(2025, 1, 1, tzinfo=UTC),
            rates={unit.value: zero_rate for unit in units},
        )
        return model, provider, price, api_key

    async def ensure_role_in_db(
        self, db: AsyncSession, model: Model, provider: Provider, price: PricingVersion
    ) -> None:
        if model.id in self._ensured_roles:
            return
        if await db.get(Provider, provider.id) is None:
            db.add(
                Provider(
                    id=provider.id,
                    adapter=provider.adapter,
                    display_name=provider.display_name,
                    base_url=provider.base_url,
                    live_url=provider.live_url,
                    endpoint_revision=provider.endpoint_revision,
                    enabled=provider.enabled,
                )
            )
            await db.flush()
        self._ensured_roles.add(model.id)
        if await db.get(Model, model.id) is None:
            db.add(
                Model(
                    id=model.id,
                    provider_id=model.provider_id,
                    upstream_id=model.upstream_id,
                    display_name=model.display_name,
                    capabilities=list(model.capabilities),
                    limits=dict(model.limits),
                    enabled=model.enabled,
                    published=model.published,
                )
            )
            await db.flush()
        self._ensured_roles.add(model.id)
        if await db.get(PricingVersion, price.id) is None:
            db.add(
                PricingVersion(
                    id=price.id,
                    model_id=price.model_id,
                    version=price.version,
                    effective_at=price.effective_at,
                    rates=dict(price.rates),
                )
            )
            await db.flush()
        self._ensured_roles.add(model.id)

    def adapter(self, provider: Provider) -> Adapter:
        if provider.base_url is None:
            raise ModelUnavailable()
        return self.adapters[provider.adapter](self.http, provider.base_url)

    def eligible(
        self,
        provider_id: str | InstrumentedAttribute[str],
        revision: int | InstrumentedAttribute[int],
    ) -> Select[tuple[ProviderCredential]]:
        query = select(ProviderCredential).where(
            ProviderCredential.provider_id == provider_id,
            ProviderCredential.endpoint_revision == revision,
            ProviderCredential.enabled.is_(True),
            ProviderCredential.secret_ref.is_not(None),
            or_(
                ProviderCredential.cooldown_until.is_(None),
                ProviderCredential.cooldown_until <= func.clock_timestamp(),
            ),
        )
        if isinstance(self.secrets, PostgresSecrets):
            query = query.where(
                exists(
                    select(ProviderSecret.reference).where(
                        ProviderSecret.reference == ProviderCredential.secret_ref,
                        ProviderSecret.credential_id == ProviderCredential.id,
                        ProviderSecret.encryption_schema_version == 1,
                        ProviderSecret.key_version.in_(self.secrets.keys),
                    )
                )
            )
        return query

    async def credential(
        self, db: AsyncSession, provider: Provider, *, check_quota: bool = True
    ) -> SelectedCredential:
        if (role := ROLE_BY_ID.get(provider.id)) is not None:
            bundle = self._role_bundle(role)
            if bundle is not None:
                return SelectedCredential(UUID(int=0), f"env:{role.id}", bundle[3])
        eligible = self.eligible(provider.id, provider.endpoint_revision)
        if check_quota:
            expiry = datetime.now(UTC).replace(second=0, microsecond=0) + timedelta(minutes=1)
            consumed = exists(
                select(RateWindow.scope).where(
                    RateWindow.scope == func.concat("credential:", ProviderCredential.id),
                    RateWindow.expires_at == expiry,
                    RateWindow.requests >= ProviderCredential.requests_per_minute,
                )
            )
            eligible = eligible.where(~consumed)
        rows = await db.scalars(
            eligible.order_by(ProviderCredential.priority, ProviderCredential.id)
        )
        try:
            async with asyncio.timeout(12):
                for row in rows:
                    if row.secret_ref is not None:
                        try:
                            return SelectedCredential(
                                row.id,
                                row.secret_ref,
                                await self.secrets.access(db, row.secret_ref, row.id),
                            )
                        except CredentialUnavailable:
                            continue
        except TimeoutError:
            raise CredentialUnavailable() from None
        raise CredentialUnavailable()

    def _query(self, *, preview: bool = False) -> Select[tuple[Model, Provider, PricingVersion]]:
        latest = (
            select(PricingVersion.id)
            .where(PricingVersion.model_id == Model.id)
            .order_by(PricingVersion.version.desc())
            .limit(1)
            .correlate(Model)
            .scalar_subquery()
        )
        query = (
            select(Model, Provider, PricingVersion)
            .join(Provider, Provider.id == Model.provider_id)
            .join(PricingVersion, PricingVersion.id == latest)
            .where(
                Provider.enabled.is_(True),
                Provider.base_url.is_not(None),
                Provider.adapter.in_(self.adapters),
                exists(self.eligible(Provider.id, Provider.endpoint_revision).correlate(Provider)),
            )
        )
        return query if preview else query.where(Model.enabled.is_(True), Model.published.is_(True))

    def _available(self, model: Model, provider: Provider, price: PricingVersion) -> bool:
        try:
            config = ModelConfig.model_validate(model, from_attributes=True)
            self.validate_capabilities(config, provider)
            validate_availability(set(config.capabilities), config.limits, set(price.rates))
        except ValueError:
            return False
        return True

    def validate_capabilities(self, config: ModelConfig, provider: Provider) -> None:
        if not config.capabilities.issubset(self.adapters[provider.adapter].capabilities):
            raise ValueError("Unsupported provider capability.")
        if provider.adapter == "gemini" and not fullmatch(GEMINI_MODEL_PATTERN, config.upstream_id):
            raise ValueError("Invalid Gemini model ID.")
        if Capability.LIVE in config.capabilities and not provider.live_url:
            raise ValueError("Live requires a configured WSS endpoint.")

    async def list(self, db: AsyncSession) -> list[PublicModel]:
        result: list[PublicModel] = []
        seen: set[str] = set()
        for role in MODEL_ROLES:
            bundle = self._role_bundle(role)
            if bundle is not None:
                model, provider, price, _ = bundle
                result.append(self._public(model, provider, price))
                seen.add(model.id)
        rows = await db.execute(self._query().order_by(Model.id))
        for model, provider, price in rows:
            if model.id not in seen and self._available(model, provider, price):
                result.append(self._public(model, provider, price))
        return result

    async def lookup(
        self,
        db: AsyncSession,
        model_id: str,
        capability: Capability | None = None,
        *,
        preview: bool = False,
    ) -> tuple[Model, Provider, PricingVersion]:
        if (role := ROLE_BY_ID.get(model_id)) is not None:
            bundle = self._role_bundle(role)
            if bundle is not None:
                model, provider, price, _ = bundle
                if capability is None or capability in model.capabilities:
                    return model, provider, price
                raise ModelUnavailable()
        row = (
            await db.execute(self._query(preview=preview).where(Model.id == model_id))
        ).one_or_none()
        if row is not None:
            model, provider, price = row
            if self._available(model, provider, price) and (
                capability is None or capability in model.capabilities
            ):
                return model, provider, price
        raise ModelUnavailable()

    async def get(self, db: AsyncSession, model_id: str) -> PublicModel:
        return self._public(*(await self.lookup(db, model_id)))

    @staticmethod
    def _public(model: Model, provider: Provider, price: PricingVersion) -> PublicModel:
        rates = PricingInput.model_validate({"rates": price.rates}).rates
        return PublicModel(
            id=model.id,
            upstream_id=model.upstream_id,
            display_name=model.display_name,
            provider_id=provider.id,
            provider_name=provider.display_name,
            capabilities=[Capability(value) for value in model.capabilities],
            limits=RequestLimits.model_validate(model.limits),
            pricing=PublicPrice(
                id=price.id,
                version=price.version,
                effective_at=price.effective_at,
                credits_per_unit={unit: rate.credits_per_unit for unit, rate in rates.items()},
            ),
        )

    async def chat(self, db: AsyncSession, model_id: str, request: ChatRequest) -> ChatEvent:
        model, provider, _ = await self._chat_target(db, model_id, request, Capability.CHAT)
        credential = await self.credential(db, provider)
        return await self.adapter(provider).complete(model.upstream_id, credential.key, request)

    async def stream_chat(
        self, db: AsyncSession, model_id: str, request: ChatRequest
    ) -> AsyncGenerator[ChatEvent, None]:
        model, provider, _ = await self._chat_target(
            db, model_id, request, Capability.CHAT_STREAMING
        )
        credential = await self.credential(db, provider)
        async with aclosing(
            self.adapter(provider).stream(model.upstream_id, credential.key, request)
        ) as events:
            async for event in events:
                yield event

    async def _chat_target(
        self, db: AsyncSession, model_id: str, request: ChatRequest, capability: Capability
    ) -> tuple[Model, Provider, PricingVersion]:
        model, provider, price = await self.lookup(db, model_id, capability)
        limit = model.limits.get("max_output_tokens")
        if limit is not None and request.max_output_tokens > limit:
            raise ProviderError("invalid_request")
        return model, provider, price


class CatalogueAdmin:
    def __init__(self, catalogue: Catalogue) -> None:
        self.catalogue = catalogue

    @staticmethod
    def _authorize(actor: Principal, roles: set[Role]) -> None:
        if actor.user.status != "active" or actor.user.role not in roles:
            raise PermissionError("Catalogue mutation forbidden.")

    async def configure_provider(
        self, db: AsyncSession, actor: Principal, provider_id: str, config: ProviderConfig
    ) -> None:
        self._authorize(actor, {Role.SUPER_ADMIN})
        provider_id = _ID.validate_python(provider_id)
        if config.adapter not in self.catalogue.adapters:
            raise ValueError("Unknown provider adapter.")
        if config.live_url and config.adapter != "gemini":
            raise ValueError("Only Gemini supports Live.")
        provider = await db.get(Provider, provider_id, with_for_update=True)
        if provider is None:
            if config.enabled:
                raise ValueError("New providers must be disabled.")
            db.add(Provider(id=provider_id, **config.model_dump()))
        else:
            if provider.adapter != config.adapter:
                raise ValueError("Provider adapter identity is immutable.")
            endpoint_changed = (provider.base_url, provider.live_url) != (
                config.base_url,
                config.live_url,
            )
            if (
                endpoint_changed
                and await db.scalar(
                    select(ProviderCredential.id)
                    .where(
                        ProviderCredential.provider_id == provider_id,
                        ProviderCredential.revoked_at.is_(None),
                    )
                    .limit(1)
                )
                is not None
            ):
                raise ValueError("Revoke existing credentials before changing endpoints.")
            if config.enabled:
                if not config.base_url:
                    raise ValueError("Enabled providers require an endpoint.")
                await self.catalogue.credential(db, provider, check_quota=False)
            provider.display_name = config.display_name
            provider.enabled = config.enabled
            if endpoint_changed:
                provider.endpoint_revision += 1
            provider.base_url = config.base_url
            provider.live_url = config.live_url
        await db.flush()

    async def configure_model(
        self,
        db: AsyncSession,
        actor: Principal,
        model_id: str,
        provider_id: str,
        config: ModelConfig,
    ) -> None:
        self._authorize(actor, _OPERATORS)
        model_id = _ID.validate_python(model_id)
        provider = await db.get(Provider, provider_id)
        if provider is None or provider.adapter not in self.catalogue.adapters:
            raise ValueError("Unknown provider.")
        self.catalogue.validate_capabilities(config, provider)
        model = await db.get(Model, model_id, with_for_update=True)
        if model is None:
            model = Model(id=model_id, provider_id=provider_id, upstream_id=config.upstream_id)
            db.add(model)
        if (model.provider_id, model.upstream_id) != (provider_id, config.upstream_id):
            raise ValueError("Model upstream identity is immutable.")
        if config.enabled or config.published:
            latest = await db.scalar(
                select(PricingVersion)
                .where(PricingVersion.model_id == model_id)
                .order_by(PricingVersion.version.desc())
                .limit(1)
            )
            validate_availability(
                set(config.capabilities), config.limits, set(latest.rates) if latest else set()
            )
        model.display_name = config.display_name
        model.capabilities = sorted(config.capabilities)
        model.limits = config.limits.model_dump()
        model.enabled = config.enabled
        model.published = config.published
        await db.flush()

    async def publish_pricing(
        self, db: AsyncSession, actor: Principal, model_id: str, pricing: PricingInput
    ) -> PricingVersion:
        self._authorize(actor, _OPERATORS)
        model = await db.get(Model, model_id, with_for_update=True)
        if model is None:
            raise ModelUnavailable()
        validate_availability(
            set(model.capabilities), RequestLimits.model_validate(model.limits), set(pricing.rates)
        )
        previous = await db.scalar(
            select(func.max(PricingVersion.version)).where(PricingVersion.model_id == model_id)
        )
        price = PricingVersion(
            model_id=model_id,
            version=(previous or 0) + 1,
            rates={
                unit.value: rate.model_dump(mode="json") for unit, rate in pricing.rates.items()
            },
        )
        db.add(price)
        await db.flush()
        return price
