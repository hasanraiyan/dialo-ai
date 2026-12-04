import asyncio
import logging
from collections.abc import Awaitable, Callable
from datetime import UTC, datetime
from uuid import UUID

from anyio import to_thread
from sqlalchemy.exc import SQLAlchemyError

from app.auth.service import Principal
from app.auth.types import Client
from app.catalogue.adapters import ProviderError, provider_request_id_context
from app.catalogue.schemas import Capability, PricingInput, UsageUnit
from app.catalogue.service import RoutingSnapshot, SelectedCredential
from app.core.identifiers import new_uuid7
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.images.adapter import BILLING_UNITS, ImageAdapter, ImageResult, OpenAIImages
from app.images.protocol import ImageRequest, validate_result

_LOG = logging.getLogger(__name__)


class ImageFlight:
    def __init__(
        self,
        credits: Credits,
        user: UUID,
        request_id: UUID,
        model: str,
        adapter: ImageAdapter,
        credential: SelectedCredential,
        request: ImageRequest,
        provider: str,
    ) -> None:
        self.credits = credits
        self.user = user
        self.id = request_id
        self.backend_span_id = new_uuid7()
        self.model = model
        self.adapter = adapter
        self.credential = credential
        self.request = request
        self.provider = provider
        self.started_at = datetime.now(UTC)
        self.started = False
        self.result: ImageResult | None = None
        self.provider_request_id: str | None = None

    @property
    def required(self) -> frozenset[Capability]:
        return (
            frozenset({Capability.IMAGE_EDIT}) if self.request.source is not None else frozenset()
        )

    async def run(self, check: Callable[[], Awaitable[None]]) -> str:
        marker = provider_request_id_context.set(None)
        try:
            await check()
            deadline = await self.credits.start(self.user, self.id, self.required)
            self.started = True
            async with asyncio.timeout(max(0, (deadline - datetime.now(UTC)).total_seconds())):
                self.result = await self.adapter.run(self.model, self.credential.key, self.request)
                if self.result.image is None:
                    raise ProviderError("invalid_response")
                try:
                    await to_thread.run_sync(
                        validate_result, self.result.image, self.request.options
                    )
                except (ValueError, CreditError):
                    raise ProviderError("invalid_response") from None
                return self.result.image
        except ProviderError as error:
            await self.credential.report_failure(self.credits.sessions, error.code)
            raise
        except TimeoutError:
            raise ProviderError("upstream_timeout") from None
        finally:
            self.provider_request_id = provider_request_id_context.get()
            provider_request_id_context.reset(marker)

    async def finalize(self) -> bool:
        try:
            async with asyncio.timeout(12):
                if not self.started:
                    await self.credits.cancel_before_start(self.user, self.id)
                elif self.result is not None and self.result.usage:
                    await self.credits.settle(
                        self.user,
                        self.id,
                        self.result.usage,
                        final=self.result.complete_usage,
                        provider_request_id=self.provider_request_id,
                    )
                else:
                    await self.credits.mark_unknown(self.user, self.id, self.provider_request_id)
            return True
        except (CreditError, SQLAlchemyError, OSError, TimeoutError):
            _LOG.warning("image_accounting_pending", extra={"inference_id": str(self.id)})
            return False


async def prepare(
    credits: Credits,
    override: ImageAdapter | None,
    principal: Principal,
    request: ImageRequest,
    duration: int,
    idempotency_digest: str | None,
) -> ImageFlight:
    if principal.session.client != Client.ANDROID:
        raise CreditError("image_entitlement_required")
    edit = request.source is not None
    required = frozenset({Capability.IMAGE_EDIT}) if edit else frozenset()
    async with credits.sessions() as db:
        model, provider, price = await credits.catalogue.lookup(
            db, request.options.model, Capability.IMAGE
        )
        if provider.base_url is None:
            raise CreditError("unsupported_image_model")
        adapter = override or OpenAIImages(credits.catalogue.http, provider.base_url)
        if not adapter.supports(model.upstream_id, edit=edit):
            raise CreditError("unsupported_image_model")
        if not required.issubset(model.capabilities):
            raise CreditError("unsupported_image_operation")
        output = model.limits.get("max_output_tokens")
        text = len(request.options.prompt.encode("utf-8")) + 128
        image_input = model.limits.get("image_input_token_ceiling")
        rates = PricingInput.model_validate({"rates": price.rates}).rates
        if output is None or (edit and image_input is None) or not BILLING_UNITS <= rates.keys():
            raise CreditError("unsupported_image_model")
        credential = await credits.catalogue.credential(db, provider)
        route = RoutingSnapshot.capture(model, provider, price)
        model_name = model.upstream_id
        provider_name = provider.id
        seconds = min(duration, model.limits.get("max_session_seconds") or duration)
    request_id = new_uuid7()
    await credits.reserve(
        user_id=principal.user.id,
        request_id=request_id,
        model_id=request.options.model,
        capability=Capability.IMAGE,
        required_capabilities=required,
        duration_seconds=seconds,
        idempotency_digest=idempotency_digest,
        credential=credential,
        route=route,
        maximum={
            UsageUnit.INPUT_TOKEN: text,
            UsageUnit.IMAGE_INPUT_TOKEN: ((image_input or 0) * (2 if request.mask else 1))
            if edit
            else 0,
            UsageUnit.IMAGE_OUTPUT_TOKEN: output,
        },
    )
    _LOG.info("image_reserved", extra={"inference_id": str(request_id)})
    return ImageFlight(
        credits,
        principal.user.id,
        request_id,
        model_name,
        adapter,
        credential,
        request,
        provider_name,
    )
