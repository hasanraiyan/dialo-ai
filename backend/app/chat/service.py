import asyncio
import json
import logging
import re
from collections.abc import AsyncGenerator, Awaitable, Callable
from contextlib import aclosing, suppress
from dataclasses import dataclass
from datetime import UTC, datetime
from uuid import UUID

from anyio import CancelScope
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker

from app.auth.service import Principal
from app.auth.types import Client, InvalidCredential
from app.catalogue.adapters import Adapter, ProviderError, provider_request_id_context
from app.catalogue.chat_types import ChatEvent, ChatRequest, Finish, ToolDelta
from app.catalogue.schemas import Capability, UsageUnit
from app.catalogue.service import RoutingSnapshot, SelectedCredential
from app.chat.schemas import Completion
from app.core.identifiers import new_uuid7
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.observability.service import schedule_backend_span

_LOG = logging.getLogger(__name__)
_ID = re.compile(r"[A-Za-z0-9_.:-]{1,12000}")
_NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_-]{0,63}")
ACCOUNTING_TIMEOUT = 15
SESSION_CHECK_SECONDS = 5


@dataclass(frozen=True)
class ProposedCall:
    id: str = ""
    name: str = ""
    arguments: str = ""


class TurnResult:
    def __init__(self, names: set[str]) -> None:
        self.parts: list[str] = []
        self.calls: dict[int, ProposedCall] = {}
        self.names = names
        self.finish: Finish | None = None
        self.usage: dict[UsageUnit, int] | None = None
        self.final_usage = False
        self.provider_request_id: str | None = None
        self.response_size = 0

    def accept(self, event: ChatEvent) -> None:
        if self.finish is not None and (event.text or event.tools or event.finish):
            raise ProviderError("invalid_response")
        if event.finish is not None:
            self.finish = event.finish
        if event.usage is not None:
            self.usage = event.usage
            self.final_usage = self.finish is not None and {
                UsageUnit.INPUT_TOKEN,
                UsageUnit.OUTPUT_TOKEN,
            }.issubset(event.usage)
        if event.text:
            self.parts.append(event.text)
            self.response_size += len(event.text)
        for delta in event.tools:
            previous = self.calls.get(delta.index, ProposedCall())
            if delta.id and previous.id and delta.id != previous.id:
                raise ProviderError("invalid_tool_call")
            if not 0 <= delta.index < 16:
                raise ProviderError("invalid_tool_call")
            call = ProposedCall(
                delta.id or previous.id,
                previous.name + (delta.name or ""),
                previous.arguments + (delta.arguments or ""),
            )
            if len(call.name) > 64 or len(call.arguments) > 32768 or len(call.id) > 12000:
                raise ProviderError("invalid_tool_call")
            self.calls[delta.index] = call
            self.response_size += len(delta.arguments or "")
        if self.response_size > 1024 * 1024:
            raise ProviderError("response_too_large")

    def validate(self) -> None:
        if self.finish is None:
            raise ProviderError("stream_incomplete")
        if self.finish == "tool_calls" and not self.calls:
            raise ProviderError("invalid_tool_call")
        if self.calls and self.finish in {"stop", "tool_calls"}:
            ids = set()
            for call in self.calls.values():
                try:
                    if (
                        not _ID.fullmatch(call.id)
                        or call.id in ids
                        or not _NAME.fullmatch(call.name)
                        or call.name not in self.names
                        or not isinstance(json.loads(call.arguments), dict)
                    ):
                        raise ValueError
                except (ValueError, RecursionError):
                    raise ProviderError("invalid_tool_call") from None
                ids.add(call.id)
            self.finish = "tool_calls"

    def proposals(self) -> list[ToolDelta]:
        if self.finish != "tool_calls":
            return []
        return [
            ToolDelta(index, call.id, call.name, call.arguments)
            for index, call in sorted(self.calls.items())
        ]


class Flight:
    def __init__(
        self,
        credits: Credits,
        user_id: UUID,
        request_id: UUID,
        public_model: str,
        upstream_model: str,
        adapter: Adapter,
        credential: SelectedCredential,
        request: ChatRequest,
        check: Callable[[], Awaitable[None]],
        stream: bool,
        trace_id: UUID,
        parent_span_id: UUID | None,
        provider: str,
        trace_retention_days: int,
        trace_sample_rate: float,
        trace_sessions: async_sessionmaker[AsyncSession],
        required: frozenset[Capability],
        preview: bool = False,
    ) -> None:
        self.credits = credits
        self.user_id = user_id
        self.id = request_id
        self.backend_span_id = new_uuid7()
        self.model = public_model
        self.upstream_model = upstream_model
        self.adapter = adapter
        self.credential = credential
        self.request = request
        self.check = check
        self.streaming = stream
        self.trace_id = trace_id
        self.parent_span_id = parent_span_id
        self.provider = provider
        self.trace_retention_days = trace_retention_days
        self.trace_sample_rate = trace_sample_rate
        self.trace_sessions = trace_sessions
        self.required = required
        self.preview = preview
        self.started_at = datetime.now(UTC)
        self.error_code: str | None = None
        self.result = TurnResult({tool.name for tool in request.tools})
        self.created = int(datetime.now(UTC).timestamp())
        self._queue: asyncio.Queue[ChatEvent] = asyncio.Queue(maxsize=1)
        self._task: asyncio.Task[None] | None = None
        self._interrupt: str | None = None
        self._accounting = False

    async def _watch(self) -> None:
        while True:
            await asyncio.sleep(SESSION_CHECK_SECONDS)
            try:
                await self.check()
                await self.credits.check_running(
                    self.user_id, self.id, self.required, preview=self.preview
                )
            except CreditError as error:
                self.stop(str(error))
                return
            except InvalidCredential:
                self.stop("session_ended")
                return
            except (SQLAlchemyError, TimeoutError, OSError):
                self.stop("authorization_unavailable")
                return

    def stop(self, code: str = "client_disconnected") -> None:
        if self._task is not None and not self._accounting and not self._interrupt:
            self._interrupt = code
            self._task.cancel()

    async def _run(self) -> None:
        started = False
        watcher: asyncio.Task[None] | None = None
        success = False
        provider_context = provider_request_id_context.set(None)
        try:
            await self.check()
            deadline = await self.credits.start(
                self.user_id, self.id, self.required, preview=self.preview
            )
            started = True
            watcher = asyncio.create_task(self._watch())
            remaining = (deadline - datetime.now(UTC)).total_seconds()
            async with asyncio.timeout(max(0, remaining)):
                if self.streaming:
                    async with aclosing(
                        self.adapter.stream(self.upstream_model, self.credential.key, self.request)
                    ) as events:
                        async for event in events:
                            self.result.accept(event)
                            if event.text or event.tools:
                                await self._queue.put(event)
                else:
                    self.result.accept(
                        await self.adapter.complete(
                            self.upstream_model, self.credential.key, self.request
                        )
                    )
                self.result.validate()
                success = True
        except TimeoutError:
            self.error_code = "upstream_timeout"
            raise ProviderError("upstream_timeout") from None
        except ProviderError as error:
            self.error_code = error.code
            await self.credential.report_failure(self.credits.sessions, error.code)
            raise
        except (SQLAlchemyError, OSError):
            self.error_code = "authorization_unavailable"
            raise ProviderError("authorization_unavailable") from None
        except asyncio.CancelledError:
            if self._interrupt is None:
                raise
            self.error_code = self._interrupt
            raise ProviderError(self._interrupt) from None
        finally:
            self._accounting = True
            self.result.provider_request_id = provider_request_id_context.get()
            provider_request_id_context.reset(provider_context)
            if watcher is not None:
                watcher.cancel()
                with suppress(asyncio.CancelledError):
                    await watcher
            try:
                await self._finalize(started, success)
            finally:
                schedule_backend_span(
                    self.trace_sessions,
                    self.user_id,
                    self.trace_id,
                    self.backend_span_id,
                    self.parent_span_id,
                    "chat.inference",
                    self.started_at,
                    datetime.now(UTC),
                    "ok" if success else "error",
                    self.model,
                    self.provider,
                    {str(unit): amount for unit, amount in self.result.usage.items()}
                    if self.result.usage
                    else None,
                    self.error_code if not success else None,
                    self.trace_retention_days,
                    self.id,
                    sample_rate=self.trace_sample_rate,
                )

    async def _finalize(self, started: bool, success: bool) -> None:
        try:
            async with asyncio.timeout(ACCOUNTING_TIMEOUT):
                if not started:
                    await self.credits.cancel_before_start(self.user_id, self.id)
                elif self.result.usage:
                    await self.credits.settle(
                        self.user_id,
                        self.id,
                        self.result.usage,
                        final=success or self.result.final_usage,
                        provider_request_id=self.result.provider_request_id,
                    )
                else:
                    await self.credits.mark_unknown(
                        self.user_id, self.id, self.result.provider_request_id
                    )
        except (CreditError, SQLAlchemyError, TimeoutError, OSError):
            # The durable hold remains eligible for recovery if accounting is unavailable.
            _LOG.warning("chat_accounting_pending", extra={"inference_id": str(self.id)})
            if success:
                raise ProviderError("accounting_unavailable") from None

    async def close(self) -> None:
        with CancelScope(shield=True):
            if self._task is None:
                await self._finalize(False, False)
                return
            if not self._task.done():
                self.stop()
            with suppress(ProviderError, CreditError, InvalidCredential, asyncio.CancelledError):
                await self._task
            if not self._accounting:
                await self._finalize(False, False)

    async def complete(self) -> TurnResult:
        self._task = asyncio.create_task(self._run())
        await asyncio.shield(self._task)
        return self.result

    async def events(self) -> AsyncGenerator[ChatEvent, None]:
        task = asyncio.create_task(self._run())
        self._task = task
        while True:
            if task.done():
                await task
                while not self._queue.empty():
                    yield self._queue.get_nowait()
                return
            chunk = asyncio.create_task(self._queue.get())
            try:
                await asyncio.wait((task, chunk), return_when=asyncio.FIRST_COMPLETED)
                if chunk.done():
                    yield chunk.result()
            finally:
                if not chunk.done():
                    chunk.cancel()
                    with suppress(asyncio.CancelledError):
                        await chunk


async def prepare(
    credits: Credits,
    principal: Principal,
    payload: Completion,
    check: Callable[[], Awaitable[None]],
    duration: int,
    trace_id: UUID,
    parent_span_id: UUID | None,
    trace_retention_days: int,
    trace_sample_rate: float,
    trace_sessions: async_sessionmaker[AsyncSession],
    *,
    preview: bool = False,
    inference_id: UUID | None = None,
) -> Flight:
    if principal.session.client != Client.ANDROID and not preview:
        raise CreditError("chat_entitlement_required")
    async with credits.sessions() as db:
        model, provider, price = await credits.catalogue.lookup(
            db, payload.model, Capability.CHAT, preview=preview
        )
        limit = min(model.limits.get("max_output_tokens") or 16384, 16384)
        max_output = payload.max_completion_tokens or payload.max_tokens or min(limit, 1024)
        if max_output > limit:
            raise CreditError("model_limit")
        try:
            normalized, input_units, images = payload.normalize(max_output)
        except (ValueError, RecursionError):
            raise CreditError("invalid_chat_payload") from None
        capabilities = {Capability.CHAT_STREAMING} if payload.stream else set()
        if payload.tools or any(
            message.calls or message.result_id for message in normalized.messages
        ):
            capabilities.add(Capability.CHAT_TOOLS)
        if payload.response_format is not None:
            capabilities.add(Capability.CHAT_STRUCTURED_OUTPUT)
        if images:
            capabilities.add(Capability.CHAT_IMAGE_INPUT)
            ceiling = model.limits.get("image_input_token_ceiling")
            if ceiling is None or images > (model.limits.get("max_images") or 0):
                raise CreditError("image_input_unavailable")
            input_units += images * ceiling
        if not capabilities.issubset(model.capabilities):
            raise CreditError("unsupported_chat_feature")
        credential = await credits.catalogue.credential(db, provider)
        adapter = credits.catalogue.adapter(provider)
        route = RoutingSnapshot.capture(model, provider, price)
        provider_name = provider.id
        upstream_model = model.upstream_id
        max_seconds = min(duration, model.limits.get("max_session_seconds") or duration)
    request_id = inference_id or new_uuid7()
    await credits.reserve(
        user_id=principal.user.id,
        request_id=request_id,
        model_id=payload.model,
        capability=Capability.CHAT,
        duration_seconds=max_seconds,
        maximum={UsageUnit.INPUT_TOKEN: input_units, UsageUnit.OUTPUT_TOKEN: max_output},
        required_capabilities=frozenset(capabilities),
        route=route,
        credential=credential,
        preview=preview,
    )
    _LOG.info("chat_reserved", extra={"inference_id": str(request_id)})
    return Flight(
        credits,
        principal.user.id,
        request_id,
        payload.model,
        upstream_model,
        adapter,
        credential,
        normalized,
        check,
        payload.stream,
        trace_id,
        parent_span_id,
        provider_name,
        trace_retention_days,
        trace_sample_rate,
        trace_sessions,
        frozenset(capabilities),
        preview,
    )
