from unittest.mock import AsyncMock

import httpx
import pytest
from pydantic import SecretStr
from sqlalchemy.ext.asyncio import AsyncSession

from app.api.admin import role_model_view
from app.catalogue.schemas import Capability
from app.catalogue.secrets import MemorySecrets
from app.catalogue.service import Catalogue, ModelUnavailable
from app.core.config import Settings, load_settings
from app.core.models import MODEL_ROLES, ROLE_BY_ID, fetch_openai_models

_URL = "postgresql://dialo_dev@127.0.0.1:55432/dialo_dev"


def test_four_hardcoded_model_roles_and_provider_types() -> None:
    assert [role.id for role in MODEL_ROLES] == ["voice", "llm", "image-gen", "image-edit"]
    assert ROLE_BY_ID["voice"].provider_type == "gemini"
    assert ROLE_BY_ID["llm"].provider_type == "openai-compatible"
    assert ROLE_BY_ID["image-gen"].provider_type == "openai"
    assert ROLE_BY_ID["image-edit"].provider_type == "openai"
    assert Capability.LIVE in ROLE_BY_ID["voice"].capabilities
    assert Capability.CHAT in ROLE_BY_ID["llm"].capabilities
    assert Capability.IMAGE in ROLE_BY_ID["image-gen"].capabilities
    assert Capability.IMAGE_EDIT in ROLE_BY_ID["image-edit"].capabilities


def test_eight_role_env_vars_are_loaded_and_secret_keys_are_redacted(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("DIALO_ENVIRONMENT", "production")
    monkeypatch.setenv("DIALO_DATABASE_URL", _URL)
    monkeypatch.setenv("DIALO_VOICE_BASE_URL", "https://generativelanguage.googleapis.com/ws/")
    monkeypatch.setenv("DIALO_VOICE_API_KEY", "voice-secret-canary")
    monkeypatch.setenv("DIALO_LLM_BASE_URL", "https://api.superlinked.com/v1/")
    monkeypatch.setenv("DIALO_LLM_API_KEY", "llm-secret-canary")
    monkeypatch.setenv("DIALO_IMAGE_GEN_BASE_URL", "https://api.openai.com/v1/")
    monkeypatch.setenv("DIALO_IMAGE_GEN_API_KEY", "img-gen-secret-canary")
    monkeypatch.setenv("DIALO_IMAGE_EDIT_BASE_URL", "https://api.openai.com/v1")
    monkeypatch.setenv("DIALO_IMAGE_EDIT_API_KEY", "img-edit-secret-canary")

    config = load_settings()

    assert config.role_credentials("voice")[0] == "https://generativelanguage.googleapis.com/ws"
    assert config.role_credentials("llm")[0] == "https://api.superlinked.com/v1"
    assert config.role_credentials("image_gen")[0] == "https://api.openai.com/v1"
    assert config.role_credentials("image_edit")[0] == "https://api.openai.com/v1"
    for canary in (
        "voice-secret-canary",
        "llm-secret-canary",
        "img-gen-secret-canary",
        "img-edit-secret-canary",
    ):
        assert canary not in repr(config)
        assert canary not in config.model_dump_json()


def test_role_model_view_status_and_redaction() -> None:
    settings = Settings(
        environment="test",
        database_url=SecretStr(_URL),
        llm_base_url="https://api.superlinked.com/v1",
        llm_api_key=SecretStr("superlinked-secret-key"),
    )
    llm_view = role_model_view(ROLE_BY_ID["llm"], settings)
    voice_view = role_model_view(ROLE_BY_ID["voice"], settings)

    assert llm_view.configured is True
    assert llm_view.api_key_configured is True
    assert llm_view.base_url == "https://api.superlinked.com/v1"
    assert "superlinked-secret-key" not in llm_view.model_dump_json()
    assert voice_view.configured is False
    assert voice_view.api_key_configured is False
    assert voice_view.base_url is None


@pytest.mark.asyncio
async def test_catalogue_resolves_env_configured_roles() -> None:
    settings = Settings(
        environment="test",
        database_url=SecretStr(_URL),
        voice_base_url="https://generativelanguage.googleapis.com/ws",
        voice_api_key=SecretStr("voice-key"),
        llm_base_url="https://api.superlinked.com/v1",
        llm_api_key=SecretStr("llm-key"),
    )
    db = AsyncMock(spec=AsyncSession)
    async with httpx.AsyncClient() as http:
        catalogue = Catalogue(http, MemorySecrets(), settings=settings)
        model, provider, _ = await catalogue.lookup(db, "llm", Capability.CHAT)
        assert model.id == "llm"
        assert model.upstream_id == ROLE_BY_ID["llm"].model_name
        assert provider.adapter == "openai-compatible"
        assert provider.base_url == "https://api.superlinked.com/v1"

        cred = await catalogue.credential(db, provider)
        assert cred.reference == "env:llm"
        assert cred.key.get_secret_value() == "llm-key"

        _, voice_provider, _ = await catalogue.lookup(db, "voice", Capability.LIVE)
        assert voice_provider.live_url == "wss://generativelanguage.googleapis.com/ws"

        with pytest.raises(ModelUnavailable):
            await catalogue.lookup(db, "llm", Capability.IMAGE)


def test_fetch_openai_models_parses_model_ids(monkeypatch: pytest.MonkeyPatch) -> None:
    def fake_get(url: str, *, headers: dict[str, str], timeout: httpx.Timeout) -> httpx.Response:
        assert url == "https://api.superlinked.com/v1/models"
        assert headers["Authorization"] == "Bearer test-key"
        return httpx.Response(
            200,
            json={"data": [{"id": "deepseek-chat"}, {"id": "deepseek-reasoner"}]},
            request=httpx.Request("GET", url),
        )

    monkeypatch.setattr(httpx, "get", fake_get)
    assert fetch_openai_models("https://api.superlinked.com/v1/", "test-key") == [
        "deepseek-chat",
        "deepseek-reasoner",
    ]
