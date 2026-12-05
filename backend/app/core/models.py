"""Hardcoded 4-role model configuration for Dialo Cloud.

Each role has a hardcoded model name and provider type (gemini, openai, or
openai-compatible), while its Base URL and API Key are read from environment
variables (8 env vars total: 4 roles x 2).

Hackathon note:
- The LLM role uses DeepSeek via Superlinked Serverless
  (https://superlinked.com/serverless) as its OpenAI-compatible inference
  endpoint.
"""

from dataclasses import dataclass
from typing import Literal

import httpx

from app.catalogue.schemas import Capability, RequestLimits

RoleId = Literal["voice", "llm", "image_gen", "image_edit"]
ProviderType = Literal["gemini", "openai", "openai-compatible"]


@dataclass(frozen=True)
class ModelRoleConfig:
    id: str
    role: RoleId
    provider_id: str
    display_name: str
    model_name: str
    provider_type: ProviderType
    capabilities: frozenset[Capability]
    limits: RequestLimits
    env_base_url: str
    env_api_key: str


# Hardcoded model roles. Update `model_name` here if a provider changes model IDs.
MODEL_ROLES: tuple[ModelRoleConfig, ...] = (
    ModelRoleConfig(
        id="voice",
        role="voice",
        provider_id="voice",
        display_name="Voice (Gemini Live)",
        model_name="gemini-3.8-live",
        provider_type="gemini",
        capabilities=frozenset(
            {
                Capability.LIVE,
                Capability.LIVE_AUDIO_INPUT,
                Capability.LIVE_AUDIO_OUTPUT,
            }
        ),
        limits=RequestLimits(
            max_input_tokens=128_000,
            max_output_tokens=8_192,
            max_session_seconds=240,
        ),
        env_base_url="DIALO_VOICE_BASE_URL",
        env_api_key="DIALO_VOICE_API_KEY",
    ),
    # LLM: DeepSeek via Superlinked Serverless (https://superlinked.com/serverless)
    # OpenAI-compatible inference endpoint for the hackathon.
    ModelRoleConfig(
        id="llm",
        role="llm",
        provider_id="llm",
        display_name="LLM (DeepSeek via Superlinked Serverless)",
        model_name="deepseek-ai/DeepSeek-V4.1-Flash-1017",
        provider_type="openai-compatible",
        capabilities=frozenset(
            {
                Capability.CHAT,
                Capability.CHAT_STREAMING,
                Capability.CHAT_STRUCTURED_OUTPUT,
                Capability.CHAT_TOOLS,
            }
        ),
        limits=RequestLimits(
            max_input_tokens=128_000,
            max_output_tokens=8_192,
        ),
        env_base_url="DIALO_LLM_BASE_URL",
        env_api_key="DIALO_LLM_API_KEY",
    ),
    ModelRoleConfig(
        id="image-gen",
        role="image_gen",
        provider_id="image-gen",
        display_name="Image Generation (OpenAI)",
        model_name="black-forest-labs/flux.1.1-pro",
        provider_type="openai",
        capabilities=frozenset({Capability.IMAGE}),
        limits=RequestLimits(max_output_tokens=4_096),
        env_base_url="DIALO_IMAGE_GEN_BASE_URL",
        env_api_key="DIALO_IMAGE_GEN_API_KEY",
    ),
    ModelRoleConfig(
        id="image-edit",
        role="image_edit",
        provider_id="image-edit",
        display_name="Image Edit (OpenAI)",
        model_name="black-forest-labs/flux.1.1-pro",
        provider_type="openai",
        capabilities=frozenset({Capability.IMAGE, Capability.IMAGE_EDIT}),
        limits=RequestLimits(
            max_output_tokens=4_096,
            max_images=1,
            image_input_token_ceiling=4_096,
        ),
        env_base_url="DIALO_IMAGE_EDIT_BASE_URL",
        env_api_key="DIALO_IMAGE_EDIT_API_KEY",
    ),
)

ROLE_BY_ID: dict[str, ModelRoleConfig] = {role.id: role for role in MODEL_ROLES}


def fetch_openai_models(base_url: str, api_key: str) -> list[str]:
    """Query `{base_url}/models` to list available model IDs (e.g. Superlinked Serverless)."""
    url = base_url.rstrip("/") + "/models"
    response = httpx.get(
        url,
        headers={"Authorization": f"Bearer {api_key}"},
        timeout=httpx.Timeout(15, connect=5),
    )
    response.raise_for_status()
    payload = response.json()
    data = payload.get("data", []) if isinstance(payload, dict) else []
    return [
        str(item["id"])
        for item in data
        if isinstance(item, dict) and isinstance(item.get("id"), str)
    ]


if __name__ == "__main__":
    import sys

    from app.core.config import load_settings

    settings = load_settings()
    llm_url, llm_key = settings.role_credentials("llm")
    if not llm_url or llm_key is None:
        print(
            "Set DIALO_LLM_BASE_URL and DIALO_LLM_API_KEY in .env or the environment first.",
            file=sys.stderr,
        )
        raise SystemExit(1)
    for model_id in fetch_openai_models(llm_url, llm_key.get_secret_value()):
        print(model_id)
