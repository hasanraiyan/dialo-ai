from datetime import datetime
from decimal import ROUND_CEILING, Decimal, localcontext
from enum import StrEnum
from typing import Annotated, Self
from urllib.parse import urlsplit
from uuid import UUID

from pydantic import (
    BaseModel,
    ConfigDict,
    Field,
    StringConstraints,
    ValidationInfo,
    field_validator,
    model_validator,
)

from app.catalogue.endpoints import normalize_endpoint

PublicID = Annotated[str, StringConstraints(pattern=r"^[a-z0-9][a-z0-9_-]{0,79}$")]
UPSTREAM_PATTERN = r"^[A-Za-z0-9][A-Za-z0-9._:+-]*(?:/[A-Za-z0-9][A-Za-z0-9._:+-]*)*$"
GEMINI_MODEL_PATTERN = r"[A-Za-z0-9][A-Za-z0-9._-]{0,159}"
UpstreamID = Annotated[str, StringConstraints(max_length=160, pattern=UPSTREAM_PATTERN)]
Name = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=100)]
Money = Annotated[Decimal, Field(ge=0, max_digits=20, decimal_places=10)]


class Capability(StrEnum):
    CHAT = "chat"
    CHAT_STREAMING = "chat_streaming"
    CHAT_STRUCTURED_OUTPUT = "chat_structured_output"
    CHAT_TOOLS = "chat_tools"
    CHAT_IMAGE_INPUT = "chat_image_input"
    LIVE = "live"
    LIVE_AUDIO_INPUT = "live_audio_input"
    LIVE_AUDIO_OUTPUT = "live_audio_output"
    IMAGE = "image"
    IMAGE_EDIT = "image_edit"


class UsageUnit(StrEnum):
    INPUT_TOKEN = "input_token"  # noqa: S105 - metering unit
    OUTPUT_TOKEN = "output_token"  # noqa: S105 - metering unit
    AUDIO_INPUT_TOKEN = "audio_input_token"  # noqa: S105 - metering unit
    AUDIO_OUTPUT_TOKEN = "audio_output_token"  # noqa: S105 - metering unit
    AUDIO_INPUT_SECOND = "audio_input_second"
    AUDIO_OUTPUT_SECOND = "audio_output_second"
    IMAGE = "image"
    IMAGE_INPUT_TOKEN = "image_input_token"  # noqa: S105 - metering unit
    IMAGE_OUTPUT_TOKEN = "image_output_token"  # noqa: S105 - metering unit


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", hide_input_in_errors=True)


class RequestLimits(Input):
    max_input_tokens: int | None = Field(default=None, gt=0)
    max_output_tokens: int | None = Field(default=None, gt=0)
    max_images: int | None = Field(default=None, gt=0)
    image_input_token_ceiling: int | None = Field(default=None, gt=0)
    max_session_seconds: int | None = Field(default=None, gt=0)


class ProviderConfig(Input):
    adapter: PublicID
    display_name: Name
    base_url: str | None = Field(default=None, max_length=512)
    live_url: str | None = Field(default=None, max_length=512)
    enabled: bool = False

    @field_validator("base_url", "live_url")
    @classmethod
    def normalize(cls, value: str | None, info: ValidationInfo) -> str | None:
        if value is None:
            return None
        return normalize_endpoint(value, "wss" if info.field_name == "live_url" else "https")

    @model_validator(mode="after")
    def default_version(self) -> Self:
        if self.base_url is not None and not urlsplit(self.base_url).path:
            self.base_url += "/v1beta" if self.adapter == "gemini" else "/v1"
        return self


class ModelConfig(Input):
    upstream_id: UpstreamID
    display_name: Name
    capabilities: frozenset[Capability]
    limits: RequestLimits
    enabled: bool = False
    published: bool = False

    @model_validator(mode="after")
    def valid_chat_features(self) -> Self:
        if Capability.IMAGE_EDIT in self.capabilities and Capability.IMAGE not in self.capabilities:
            raise ValueError("Image edits require the image capability.")
        features = {
            Capability.CHAT_STREAMING,
            Capability.CHAT_TOOLS,
            Capability.CHAT_IMAGE_INPUT,
            Capability.CHAT_STRUCTURED_OUTPUT,
        }
        if {
            Capability.LIVE_AUDIO_INPUT,
            Capability.LIVE_AUDIO_OUTPUT,
        } & self.capabilities and Capability.LIVE not in self.capabilities:
            raise ValueError("Live audio requires the Live capability.")
        if features & self.capabilities and Capability.CHAT not in self.capabilities:
            raise ValueError("Chat features require the chat capability.")
        if Capability.CHAT_IMAGE_INPUT in self.capabilities and (
            self.limits.max_images is None or self.limits.image_input_token_ceiling is None
        ):
            raise ValueError("Chat images require an image count and token ceiling.")
        return self


class Price(Input):
    credits_per_unit: Money
    provider_cost_usd: Money
    markup_multiplier: Money

    @classmethod
    def from_provider_cost(
        cls, provider_cost_usd: Decimal, markup_multiplier: Decimal, credits_per_usd: Decimal
    ) -> "Price":
        if not credits_per_usd.is_finite() or credits_per_usd <= 0:
            raise ValueError("Credit conversion must be positive and finite.")
        with localcontext() as context:
            context.prec = 80
            rate = (
                (provider_cost_usd * markup_multiplier * credits_per_usd)
                .quantize(Decimal("0.0000000001"), rounding=ROUND_CEILING)
                .normalize()
            )
        return cls(
            credits_per_unit=rate,
            provider_cost_usd=provider_cost_usd,
            markup_multiplier=markup_multiplier,
        )


class PricingInput(Input):
    rates: dict[UsageUnit, Price] = Field(min_length=1)


class PublicPrice(BaseModel):
    id: UUID
    version: int
    effective_at: datetime
    credits_per_unit: dict[UsageUnit, Decimal]


class PublicModel(BaseModel):
    id: str
    upstream_id: str
    display_name: str
    provider_id: str
    provider_name: str
    capabilities: list[Capability]
    limits: RequestLimits
    available: bool = True
    pricing: PublicPrice
