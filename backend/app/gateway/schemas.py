from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

CallStatusLiteral = Literal[
    "accepted",
    "awaiting_approval",
    "queued",
    "scheduled",
    "dialing",
    "ringing",
    "in_progress",
    "finalizing",
    "completed",
    "no_answer",
    "recipient_busy",
    "declined",
    "cancelled",
    "expired",
    "timed_out",
    "human_takeover",
    "failed",
    "interrupted",
]

TERMINAL_CALL_STATUSES: frozenset[str] = frozenset(
    {
        "completed",
        "no_answer",
        "recipient_busy",
        "declined",
        "cancelled",
        "expired",
        "timed_out",
        "human_takeover",
        "failed",
        "interrupted",
    }
)


class DeviceSimInput(BaseModel):
    model_config = ConfigDict(extra="forbid")

    sim_id: str = Field(min_length=1, max_length=120)
    carrier: str = Field(default="", max_length=120)
    label: str = Field(default="", max_length=120)
    is_default: bool = False


class DeviceSimOut(BaseModel):
    sim_id: str
    carrier: str
    label: str
    is_default: bool


class DeviceRegisterRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    name: str = Field(min_length=1, max_length=120)
    is_default: bool = False
    fcm_token: str | None = Field(default=None, max_length=512)
    sims: list[DeviceSimInput] = Field(default_factory=list, max_length=8)


class DeviceRegisterResponse(BaseModel):
    device_id: UUID
    device_token: str
    name: str
    is_default: bool
    sims: list[DeviceSimOut]


class DeviceSummaryOut(BaseModel):
    device_id: UUID
    name: str
    is_default: bool
    online: bool
    availability: str
    sims: list[DeviceSimOut]


class DeviceStatusOut(BaseModel):
    device_id: UUID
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


class DeviceHeartbeatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    call_state: str = Field(default="idle", max_length=32)
    ai_enabled: bool = False
    voice_model_ready: bool = False
    audio_helper_ready: bool = False
    default_dialer: bool = False
    remote_calling_enabled: bool = False
    queued_calls: int = Field(default=0, ge=0, le=100)
    fcm_token: str | None = Field(default=None, max_length=512)
    sims: list[DeviceSimInput] | None = Field(default=None, max_length=8)


class PendingCallJobOut(BaseModel):
    call_id: UUID
    mode: str = "managed_ai"
    phone_number: str
    objective: str
    instructions: str
    language: str
    max_duration_seconds: int
    if_busy: str
    sim_id: str | None
    idempotency_key: str | None
    expires_at: datetime | None
    expires_at_ms: int | None = None
    requires_approval: bool = False


class DeviceHeartbeatResponse(BaseModel):
    device_id: UUID
    server_time: datetime
    pending_jobs: list[PendingCallJobOut]


class CallEventIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    seq: int = Field(ge=0)
    event_type: str = Field(min_length=1, max_length=48)
    status: CallStatusLiteral
    phone_state: str = Field(default="unknown", max_length=32)
    agent_state: str = Field(default="idle", max_length=32)
    failure_code: str | None = Field(default=None, max_length=64)
    failure_message: str | None = Field(default=None, max_length=1000)
    ended_by: str | None = Field(default=None, max_length=32)
    payload: dict[str, object] = Field(default_factory=dict)


class CallResultIn(BaseModel):
    model_config = ConfigDict(extra="forbid")

    outcome: str = Field(min_length=1, max_length=64)
    summary: str = Field(default="", max_length=10000)
    key_findings: list[str] = Field(default_factory=list, max_length=50)
    action_items: list[str] = Field(default_factory=list, max_length=50)
    commitments_made: list[str] = Field(default_factory=list, max_length=50)
    transcript_available: bool = False
    retention_hours: int = Field(default=24, ge=1, le=720)


class CallJobStatusOut(BaseModel):
    call_id: UUID
    device_id: UUID
    status: str
    phone_state: str
    agent_state: str
    connected_duration_seconds: int
    max_duration_seconds: int
    terminal: bool
    failure_code: str | None = None
    failure_message: str | None = None
    ended_by: str | None = None


class ReconcileCallItem(BaseModel):
    model_config = ConfigDict(extra="forbid")

    call_id: UUID
    status: CallStatusLiteral
    phone_state: str = Field(default="unknown", max_length=32)
    agent_state: str = Field(default="stopped", max_length=32)
    ended_at: datetime | None = None
    failure_code: str | None = Field(default=None, max_length=64)
    failure_message: str | None = Field(default=None, max_length=1000)
    ended_by: str | None = Field(default=None, max_length=32)


class DeviceReconcileRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    calls: list[ReconcileCallItem] = Field(default_factory=list, max_length=100)


class DeviceReconcileResponse(BaseModel):
    reconciled_call_ids: list[UUID]
