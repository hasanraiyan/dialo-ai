from datetime import UTC, datetime, timedelta
from unittest.mock import AsyncMock
from uuid import UUID

import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app.core.config import Settings
from app.core.identifiers import new_uuid7
from app.gateway.commands import call_command
from app.gateway.models import CallJob
from app.gateway.schemas import (
    CallEventIn,
    CallResultIn,
    DeviceHeartbeatRequest,
    DeviceRegisterRequest,
    DeviceSimInput,
)
from app.gateway.service import DeviceConnectionHub, to_call_job_status
from app.main import create_app


def test_gateway_schemas_validate_fields() -> None:
    req = DeviceRegisterRequest(
        name="Pixel 9",
        is_default=True,
        sims=[DeviceSimInput(sim_id="sim_1", carrier="Jio", label="SIM 1", is_default=True)],
    )
    assert req.name == "Pixel 9"
    assert len(req.sims) == 1

    hb = DeviceHeartbeatRequest(
        call_state="idle",
        ai_enabled=True,
        voice_model_ready=True,
        audio_helper_ready=True,
        default_dialer=True,
        remote_calling_enabled=True,
        queued_calls=0,
    )
    assert hb.ai_enabled is True

    ev = CallEventIn(
        seq=1,
        event_type="state_changed",
        status="in_progress",
        phone_state="active",
        agent_state="listening",
    )
    assert ev.status == "in_progress"

    with pytest.raises(ValidationError):
        CallEventIn(seq=1, event_type="bad", status="not_a_real_status")  # type: ignore[arg-type]

    res = CallResultIn(
        outcome="objective_achieved",
        summary="Booked slot",
        key_findings=["11 AM"],
        action_items=["Confirm"],
        transcript_available=True,
    )
    assert res.retention_hours == 24


@pytest.mark.asyncio
async def test_device_connection_hub_lifecycle() -> None:
    hub = DeviceConnectionHub()
    dev_id: UUID = new_uuid7()
    ws1 = AsyncMock()
    ws2 = AsyncMock()

    await hub.register(dev_id, ws1)
    assert hub.is_connected(dev_id)

    sent = await hub.send_command(dev_id, {"type": "ping"})
    assert sent is True
    ws1.send_json.assert_awaited_once_with({"type": "ping"})

    # Registering a second socket closes the previous one
    await hub.register(dev_id, ws2)
    ws1.close.assert_awaited_once_with(code=1000)
    assert hub.is_connected(dev_id)

    # Unregistering stale socket does not remove active one
    hub.unregister(dev_id, ws1)
    assert hub.is_connected(dev_id)

    hub.unregister(dev_id, ws2)
    assert not hub.is_connected(dev_id)
    assert await hub.send_command(dev_id, {"type": "ping"}) is False


def test_to_call_job_status_computes_duration_and_terminal() -> None:
    now = datetime.now(UTC)
    job = CallJob(
        call_id=new_uuid7(),
        user_id=new_uuid7(),
        device_id=new_uuid7(),
        phone_number="+919999999999",
        objective="Check timing",
        status="completed",
        phone_state="disconnected",
        agent_state="stopped",
        max_duration_seconds=180,
        created_at=now - timedelta(seconds=120),
        connected_at=now - timedelta(seconds=45),
        ended_at=now,
        ended_by="ai",
    )
    out = to_call_job_status(job)
    assert out.terminal is True
    assert out.connected_duration_seconds == 45
    assert out.ended_by == "ai"


def test_call_command_preserves_server_deadline_and_approval() -> None:
    created = datetime(2026, 12, 5, 10, 0, tzinfo=UTC)
    deadline = created + timedelta(minutes=10)
    job = CallJob(call_id=new_uuid7(), created_at=created, expires_at=deadline)
    command = call_command(job, requires_approval=True)
    call = command["call"]

    assert command["type"] == "approval_required"
    assert isinstance(call, dict)
    assert call["call_id"] == str(job.call_id)
    assert call["requires_approval"] is True
    assert call["created_at_ms"] == int(created.timestamp() * 1000)
    assert call["expires_at_ms"] == int(deadline.timestamp() * 1000)


def test_gateway_routes_require_authentication() -> None:
    app = create_app(
        Settings(
            environment="test",
            database_url="postgresql+asyncpg://user:pass@localhost:5432/dialo",
        )
    )
    with TestClient(app) as client:
        assert client.get("/api/v1/gateway/devices").status_code in (401, 503)
        assert (
            client.post(
                "/api/v1/gateway/device/heartbeat",
                json={"call_state": "idle"},
            ).status_code
            == 401
        )


def test_call_input_accepts_e164_and_shortcodes() -> None:
    import pytest
    from pydantic import ValidationError

    from app.api.voice import CallInput

    device_id = new_uuid7()
    assert CallInput(to="+919876543210", device_id=device_id).to == "+919876543210"
    assert CallInput(to="1991", device_id=device_id).to == "1991"
    with pytest.raises(ValidationError):
        CallInput(to="12", device_id=device_id)
    with pytest.raises(ValidationError):
        CallInput(to="abc", device_id=device_id)
