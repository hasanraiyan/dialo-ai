from os import environ

import httpx
import pytest
from pydantic import SecretStr

from app.catalogue.adapters import ChatRequest, GeminiAdapter, Message, OpenAIAdapter, ProviderError
from app.catalogue.schemas import UsageUnit
from app.catalogue.secrets import Credentials, ProviderSettings


@pytest.mark.asyncio
@pytest.mark.parametrize("provider", ["openai", "gemini"])
async def test_live_provider_chat_contract(provider: str) -> None:
    if environ.get("DIALO_RUN_PROVIDER_SMOKE") != "1":
        pytest.skip("Live provider smoke is opt-in.")
    name = provider.upper()
    model = environ.get(f"{name}_SMOKE_MODEL")
    key = environ.get(f"{name}_API_KEY")
    if not model or not key:
        pytest.skip(f"Set {name}_SMOKE_MODEL and {name}_API_KEY to verify {provider}.")
    settings = ProviderSettings.model_validate(
        {
            f"{provider}_api_key": SecretStr(key),
            **(
                {f"{provider}_base_url": environ[f"{name}_BASE_URL"]}
                if f"{name}_BASE_URL" in environ
                else {}
            ),
        }
    )
    credential = Credentials(settings, local=True).resolve(provider, f"env:{provider}")
    request = ChatRequest((Message("user", "Reply with only the word hello."),), 64)
    async with httpx.AsyncClient(
        timeout=httpx.Timeout(30, connect=5), trust_env=False, follow_redirects=False
    ) as client:
        adapter_type = OpenAIAdapter if provider == "openai" else GeminiAdapter
        adapter = adapter_type(client, settings)
        try:
            result = await adapter.complete(model, credential, request)
            events = [event async for event in adapter.stream(model, credential, request)]
        except ProviderError as error:
            pytest.fail(f"{provider} smoke failed ({error.code}).", pytrace=False)
    assert bool(result.text)
    assert result.finish == "stop"
    assert result.usage is not None and result.usage.get(UsageUnit.INPUT_TOKEN, 0) > 0
    assert any(event.text for event in events)
    assert any(event.finish == "stop" for event in events)
    assert any(event.usage and event.usage.get(UsageUnit.INPUT_TOKEN, 0) > 0 for event in events)
