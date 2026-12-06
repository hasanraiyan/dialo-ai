from datetime import datetime

from pydantic import BaseModel


class Sim(BaseModel):
    sim_id: str
    carrier: str
    label: str
    is_default: bool


class Device(BaseModel):
    device_id: str
    name: str
    is_default: bool
    online: bool
    availability: str
    sims: list[Sim]


class DeviceStatus(BaseModel):
    device_id: str
    online: bool
    last_seen_at: datetime | None
    call_state: str
    ai_enabled: bool
    voice_model_ready: bool
    audio_helper_ready: bool
    default_dialer: bool
    remote_calling_enabled: bool
    queued_calls: int
    can_make_call: bool


class Capabilities(DeviceStatus):
    supports_native_calls: bool


class Call(BaseModel):
    id: str
    call_id: str
    device_id: str
    status: str
    phone_state: str
    agent_state: str
    connected_duration_seconds: int
    max_duration_seconds: int
    terminal: bool
    failure_code: str | None = None
    failure_message: str | None = None
    ended_by: str | None = None
    mode: str
    created_at: datetime


class CallPage(BaseModel):
    calls: list[Call]
    next_cursor: str | None = None


class CallEvent(BaseModel):
    id: str
    seq: int
    event_type: str
    status: str
    phone_state: str
    agent_state: str
    created_at: datetime
