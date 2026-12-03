from collections.abc import AsyncGenerator, Mapping
from contextlib import aclosing

from pydantic import TypeAdapter
from sqlalchemy import Select, func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.service import Principal
from app.auth.types import Role
from app.catalogue.adapters import Adapter, ChatEvent, ChatRequest, ProviderError
from app.catalogue.models import Model, PricingVersion, Provider
from app.catalogue.schemas import (
    Capability,
    ModelConfig,
    PricingInput,
    ProviderConfig,
    PublicID,
    PublicModel,
    PublicPrice,
    RequestLimits,
    UsageUnit,
)
from app.catalogue.secrets import Credentials

_CHAT_RATES = {UsageUnit.INPUT_TOKEN, UsageUnit.OUTPUT_TOKEN}

_ID = TypeAdapter(PublicID)
_operators = {Role.ADMIN, Role.SUPER_ADMIN}


class ModelUnavailable(Exception):
    pass


class Catalogue:
    def __init__(self, adapters: Mapping[str, Adapter], credentials: Credentials) -> None:
        self.adapters = dict(adapters)
        self.credentials = credentials

    def validate_provider(self, config: ProviderConfig) -> None:
        if config.adapter not in self.adapters:
            raise ValueError("Unknown provider adapter.")
        self.credentials.validate(config.adapter, config.secret_ref)

    def _query(self) -> Select[tuple[Model, Provider, PricingVersion]]:
        latest = (
            select(PricingVersion.id)
            .where(PricingVersion.model_id == Model.id)
            .order_by(PricingVersion.version.desc())
            .limit(1)
            .correlate(Model)
            .scalar_subquery()
        )
        return (
            select(Model, Provider, PricingVersion)
            .join(Provider, Provider.id == Model.provider_id)
            .join(PricingVersion, PricingVersion.id == latest)
            .where(
                Model.enabled.is_(True),
                Provider.enabled.is_(True),
                Provider.adapter.in_(self.adapters),
            )
        )

    def _available(self, model: Model, provider: Provider) -> bool:
        return set(model.capabilities).issubset(self.adapters[provider.adapter].capabilities)

    async def list(self, db: AsyncSession) -> list[PublicModel]:
        rows = await db.execute(self._query().order_by(Model.id))
        return [
            self._public(model, provider, price)
            for model, provider, price in rows
            if self._available(model, provider)
        ]

    async def lookup(
        self, db: AsyncSession, model_id: str, capability: Capability | None = None
    ) -> tuple[Model, Provider, PricingVersion]:
        row = (await db.execute(self._query().where(Model.id == model_id))).one_or_none()
        if row is not None:
            model, provider, price = row
            if self._available(model, provider) and (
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
        adapter, model, reference = await self._chat_target(db, model_id, request)
        return await adapter.complete(
            model.upstream_id,
            self.credentials.resolve(reference.adapter, reference.secret_ref),
            request,
        )

    async def stream_chat(
        self, db: AsyncSession, model_id: str, request: ChatRequest
    ) -> AsyncGenerator[ChatEvent, None]:
        adapter, model, provider = await self._chat_target(db, model_id, request)
        key = self.credentials.resolve(provider.adapter, provider.secret_ref)
        async with aclosing(adapter.stream(model.upstream_id, key, request)) as events:
            async for event in events:
                yield event

    async def _chat_target(
        self, db: AsyncSession, model_id: str, request: ChatRequest
    ) -> tuple[Adapter, Model, Provider]:
        model, provider, _ = await self.lookup(db, model_id, Capability.CHAT)
        limit = model.limits.get("max_output_tokens")
        if limit is not None and request.max_output_tokens > limit:
            raise ProviderError("invalid_request")
        return self.adapters[provider.adapter], model, provider


class CatalogueAdmin:
    """Transactional service for future authenticated admin endpoints."""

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
        self.catalogue.validate_provider(config)
        provider = await db.get(Provider, provider_id, with_for_update=True)
        if provider is None:
            db.add(Provider(id=provider_id, **config.model_dump()))
        else:
            if provider.adapter != config.adapter:
                raise ValueError("Provider adapter identity is immutable.")
            provider.display_name = config.display_name
            provider.secret_ref = config.secret_ref
            provider.enabled = config.enabled
        await db.flush()

    async def configure_model(
        self,
        db: AsyncSession,
        actor: Principal,
        model_id: str,
        provider_id: str,
        config: ModelConfig,
    ) -> None:
        self._authorize(actor, _operators)
        model_id = _ID.validate_python(model_id)
        provider = await db.get(Provider, provider_id)
        if provider is None or provider.adapter not in self.catalogue.adapters:
            raise ValueError("Unknown provider.")
        if not config.capabilities.issubset(self.catalogue.adapters[provider.adapter].capabilities):
            raise ValueError("Unsupported provider capability.")
        model = await db.get(Model, model_id, with_for_update=True)
        if model is None:
            model = Model(id=model_id, provider_id=provider_id, upstream_id=config.upstream_id)
            db.add(model)
        if (model.provider_id, model.upstream_id) != (provider_id, config.upstream_id):
            raise ValueError("Model upstream identity is immutable.")
        if config.enabled:
            latest = await db.scalar(
                select(PricingVersion)
                .where(PricingVersion.model_id == model_id)
                .order_by(PricingVersion.version.desc())
                .limit(1)
            )
            if latest is None:
                raise ValueError("Enabled models require pricing.")
            if Capability.CHAT in config.capabilities and not _CHAT_RATES.issubset(latest.rates):
                raise ValueError("Chat pricing requires both input and output token rates.")
        model.display_name = config.display_name
        model.capabilities = sorted(config.capabilities)
        model.limits = config.limits.model_dump()
        model.enabled = config.enabled
        await db.flush()

    async def publish_pricing(
        self, db: AsyncSession, actor: Principal, model_id: str, pricing: PricingInput
    ) -> PricingVersion:
        self._authorize(actor, _operators)
        model = await db.get(Model, model_id, with_for_update=True)
        if model is None:
            raise ModelUnavailable()
        if Capability.CHAT in model.capabilities and not _CHAT_RATES.issubset(pricing.rates):
            raise ValueError("Chat pricing requires both input and output token rates.")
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
