from datetime import datetime
from typing import Annotated, Literal, Self
from uuid import UUID

from pydantic import (
    AwareDatetime,
    BaseModel,
    ConfigDict,
    Field,
    StrictBool,
    StrictInt,
    StringConstraints,
    model_validator,
)

Name = Annotated[
    str, StringConstraints(min_length=1, max_length=120, pattern=r"^[A-Za-z0-9_.:/ -]+$")
]
Label = Annotated[
    str, StringConstraints(min_length=1, max_length=120, pattern=r"^[A-Za-z0-9_.-]+$")
]
TraceStatus = Literal["ok", "error", "running", "cancelled", "unknown"]
HistoryText = Annotated[str, StringConstraints(min_length=1, max_length=65_536)]


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", hide_input_in_errors=True)


class PreferencesPatch(Input):
    history_enabled: StrictBool | None = None
    metadata_tracing_enabled: StrictBool | None = None
    trace_content_enabled: StrictBool | None = None

    @model_validator(mode="after")
    def has_updates(self) -> Self:
        if not any(
            value is not None
            for value in (
                self.history_enabled,
                self.metadata_tracing_enabled,
                self.trace_content_enabled,
            )
        ):
            raise ValueError("At least one preference is required.")
        return self


class PreferencesView(BaseModel):
    history_enabled: bool
    metadata_tracing_enabled: bool
    trace_content_enabled: bool
    history_retention_days: int
    trace_retention_days: int


class HistoryMessageInput(Input):
    role: Literal["user", "assistant"]
    content: HistoryText

    @model_validator(mode="after")
    def bounded_bytes(self) -> Self:
        if len(self.content.encode("utf-8")) > 65_536:
            raise ValueError("Message text exceeds the storage limit.")
        return self


class ConversationCreate(Input):
    title: Annotated[str, StringConstraints(min_length=1, max_length=160)]
    messages: list[HistoryMessageInput] = Field(min_length=1, max_length=100)

    @model_validator(mode="after")
    def bounded_total(self) -> Self:
        if not self.title.strip():
            raise ValueError("Conversation title must not be blank.")
        if sum(len(message.content.encode("utf-8")) for message in self.messages) > 262_144:
            raise ValueError("Conversation text exceeds the upload limit.")
        return self


class HistoryMessageView(BaseModel):
    id: UUID
    role: str
    content: str
    created_at: datetime


class ConversationSummary(BaseModel):
    id: UUID
    title: str
    created_at: datetime
    updated_at: datetime
    expires_at: datetime
    message_count: int


class ConversationView(ConversationSummary):
    messages: list[HistoryMessageView]


class TraceSpanInput(Input):
    trace_id: UUID
    span_id: UUID
    parent_span_id: UUID | None = None
    name: Name
    status: TraceStatus = "unknown"
    started_at: datetime | None = None
    ended_at: datetime | None = None
    model: Label | None = None
    provider: (
        Annotated[str, StringConstraints(max_length=40, pattern=r"^[A-Za-z0-9_.-]*$")] | None
    ) = None
    usage: (
        dict[
            Annotated[
                str, StringConstraints(min_length=1, max_length=40, pattern=r"^[A-Za-z0-9_.-]+$")
            ],
            StrictInt,
        ]
        | None
    ) = None
    error_code: (
        Annotated[str, StringConstraints(max_length=64, pattern=r"^[A-Za-z0-9_.-]*$")] | None
    ) = None
    correlation_id: UUID | None = None
    partial: bool = False
    content: Annotated[str, StringConstraints(max_length=4096)] | None = None

    @model_validator(mode="after")
    def validate_values(self) -> Self:
        for value in (self.started_at, self.ended_at):
            if value is not None and value.tzinfo is None:
                raise ValueError("Trace timestamps must include a timezone.")
        if self.usage is not None and (
            len(self.usage) > 16
            or any(value < 0 or value > 1_000_000_000_000_000 for value in self.usage.values())
        ):
            raise ValueError("Invalid trace usage metadata.")
        return self


class TraceBatch(Input):
    spans: list[TraceSpanInput] = Field(min_length=1, max_length=100)

    @model_validator(mode="after")
    def unique_spans(self) -> Self:
        if len({span.span_id for span in self.spans}) != len(self.spans):
            raise ValueError("Duplicate span ID in batch.")
        by_id = {span.span_id: span for span in self.spans}
        for span in self.spans:
            parent = by_id.get(span.parent_span_id) if span.parent_span_id is not None else None
            if parent is not None and parent.trace_id != span.trace_id:
                raise ValueError("Trace parent relationships must stay within the trace.")
        parents = {span.span_id: span.parent_span_id for span in self.spans}
        for span_id in parents:
            visited: set[UUID] = set()
            current: UUID | None = span_id
            while current in parents:
                if current in visited:
                    raise ValueError("Trace parent relationships cannot contain cycles.")
                visited.add(current)
                current = parents[current]
        return self


class TraceIngestResult(BaseModel):
    accepted: int
    duplicates: int
    sampled_out: int = Field(default=0, exclude_if=lambda count: count == 0)


class TraceFilters(Input):
    limit: int = Field(default=50, ge=1, le=100)
    offset: int = Field(default=0, ge=0, le=100_000)
    from_time: AwareDatetime | None = None
    to_time: AwareDatetime | None = None
    model: Label | None = None
    provider: Annotated[Label, Field(max_length=40)] | None = None
    status: TraceStatus | None = None


class TraceSummary(BaseModel):
    trace_id: UUID
    updated_at: datetime
    span_count: int
    status: str


class TraceSpanView(BaseModel):
    span_id: UUID
    parent_span_id: UUID | None
    source: str
    name: str
    status: str
    started_at: datetime | None
    ended_at: datetime | None
    duration_ms: int | None
    offset_ms: int | None
    model: str | None
    provider: str | None
    usage: dict[str, int] | None
    error_code: str | None
    correlation_id: UUID | None
    partial: bool
    clock_skewed: bool
    verified_usage: dict[str, int] | None = None
    charged_microcredits: str | None = None


class TraceView(BaseModel):
    trace_id: UUID
    partial: bool
    spans: list[TraceSpanView]


class TraceContentAccess(Input):
    reason: Annotated[str, StringConstraints(min_length=1, max_length=500)]


class TraceContentView(BaseModel):
    span_id: UUID
    redacted_content: str
