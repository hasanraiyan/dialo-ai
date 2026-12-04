import asyncio
import json
import logging
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from uuid import UUID

from anyio import CancelScope
from fastapi import WebSocket
from sqlalchemy.exc import SQLAlchemyError
from starlette.websockets import WebSocketDisconnect
from websockets.exceptions import WebSocketException

from app.auth.types import InvalidCredential
from app.catalogue.adapters import ProviderError
from app.catalogue.schemas import Capability, PricingInput, UsageUnit
from app.catalogue.service import RoutingSnapshot, SelectedCredential
from app.credits.service import Credits
from app.credits.wallet import CreditError
from app.live.protocol import (
    LIVE_UNITS,
    MAX_CLIENT_FRAME,
    MAX_PROVIDER_FRAME,
    ClientFrame,
    LiveError,
    Setup,
    client_frame,
    decode,
    encode,
    update_tools,
    usage_report,
)
from app.live.upstream import Connector, Socket

_LOG = logging.getLogger(__name__)
CHECK_INTERVAL = 3
FRAME_TIMEOUT = 4
HEADROOM_TURNS = 2


@dataclass(frozen=True)
class LiveTarget:
    upstream_setup: dict[str, object]
    url: str
    credential: SelectedCredential
    route: RoutingSnapshot
    turn_ceiling: dict[UsageUnit, int]
    duration: int

    def remaining_headroom(self, totals: dict[UsageUnit, int]) -> dict[UsageUnit, int]:
        return {
            unit: totals.get(unit, 0) + limit * HEADROOM_TURNS
            for unit, limit in self.turn_ceiling.items()
        }


async def target_for(credits: Credits, setup: Setup, session_seconds: int) -> LiveTarget:
    async with credits.sessions() as db:
        model, provider, price = await credits.catalogue.lookup(
            db, setup.public_model, Capability.LIVE
        )
        if provider.adapter != "gemini" or not provider.live_url:
            raise LiveError("model_unavailable")
        context_limit = model.limits.get("max_input_tokens")
        output_limit = model.limits.get("max_output_tokens")
        rates = PricingInput.model_validate({"rates": price.rates}).rates
        if (
            context_limit is None
            or output_limit is None
            or context_limit <= 0
            or output_limit <= 0
            or not set(LIVE_UNITS) <= rates.keys()
        ):
            raise LiveError("model_unavailable")
        policy = await credits.runtime_policy(db)
        if policy is not None:
            if not policy.flags.live:
                raise LiveError("feature_disabled")
            session_seconds = policy.settings.live_session_seconds
        payload = setup.upstream(model.upstream_id, output_limit)
        credential = await credits.catalogue.credential(db, provider)
        duration = min(session_seconds, model.limits.get("max_session_seconds") or session_seconds)
        return LiveTarget(
            payload,
            provider.live_url,
            credential,
            RoutingSnapshot.capture(model, provider, price),
            {
                UsageUnit.INPUT_TOKEN: context_limit,
                UsageUnit.AUDIO_INPUT_TOKEN: context_limit,
                UsageUnit.OUTPUT_TOKEN: output_limit,
                UsageUnit.AUDIO_OUTPUT_TOKEN: output_limit,
            },
            duration,
        )


async def receive_client(websocket: WebSocket) -> dict[str, object]:
    event = await websocket.receive()
    if event["type"] == "websocket.disconnect":
        raise WebSocketDisconnect(event.get("code", 1006))
    raw = event.get("text")
    if raw is None:
        raw = event.get("bytes")
    if raw is None:
        raise LiveError("invalid_frame")
    return decode(raw, MAX_CLIENT_FRAME, "invalid_frame")


class IngressRate:
    """Allow normal PCM pacing and bounded bursts from device/network buffering."""

    def __init__(self, now: float) -> None:
        self.last = now
        self.frames = 80.0
        self.audio = 32_000.0

    def admit(self, now: float, audio_bytes: int) -> None:
        elapsed = now - self.last
        self.last = now
        self.frames = min(80.0, self.frames + elapsed * 80.0)
        self.audio = min(32_000.0, self.audio + elapsed * 32_000.0)
        if self.frames < 1 or self.audio < audio_bytes:
            raise LiveError("rate_limited")
        self.frames -= 1
        self.audio -= audio_bytes


class LiveSession:
    def __init__(
        self,
        websocket: WebSocket,
        credits: Credits,
        connector: Connector,
        user_id: UUID,
        inference_id: UUID,
        setup: Setup,
        target: LiveTarget,
        check: Callable[[], Awaitable[None]],
        idle_timeout: int,
    ) -> None:
        self.websocket = websocket
        self.credits = credits
        self.connect = connector
        self.user_id = user_id
        self.id = inference_id
        self.setup = setup
        self.target = target
        self.check = check
        self.idle_timeout = idle_timeout
        self.clock = asyncio.get_running_loop().time
        self.last_activity = self.clock()
        self.ingress = IngressRate(self.last_activity)
        self.lock = asyncio.Lock()
        self.pending_tools: dict[str, str] = {}
        self.upstream: Socket | None = None
        self.ready = False
        self.started = False
        self.setup_attempted = False
        self.accepting = True
        self.activity_open = False
        self.explicit_turns = 0
        self.client_epoch = 0
        self.completed_epoch = 0
        self.turn_epoch: int | None = None
        self.has_reported_turn = False
        self.uncertain = False
        self.totals = dict.fromkeys(LIVE_UNITS, 0)
        self.unclassified_input = 0
        self.unclassified_output = 0
        self.at_risk = dict.fromkeys(LIVE_UNITS, 0)
        self.authorized = target.remaining_headroom(self.totals)

    async def run(self) -> None:
        tasks: tuple[asyncio.Task[None], ...] = ()
        try:
            await self.check()
            deadline = await self.credits.start(self.user_id, self.id)
            self.started = True
            _LOG.info("live_started", extra={"inference_id": str(self.id)})
            seconds = max(0.0, (deadline - datetime.now(UTC)).total_seconds())
            async with asyncio.timeout(seconds):
                tasks = (
                    asyncio.create_task(self._read_client()),
                    asyncio.create_task(self._read_provider()),
                    asyncio.create_task(self._monitor()),
                )
                done, _ = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
                for task in tasks:
                    if task in done and task.exception() is not None:
                        task.result()
        except TimeoutError:
            raise LiveError("deadline") from None
        except ProviderError as error:
            await self.target.credential.report_failure(self.credits.sessions, error.code)
            raise LiveError("provider_unavailable") from None
        finally:
            # Cancel the pumps first. The upstream context completes its close before accounting.
            self.accepting = False
            with CancelScope(shield=True):
                for task in tasks:
                    if not task.done():
                        task.cancel()
                if tasks:
                    await asyncio.gather(*tasks, return_exceptions=True)
                await self._finalize()

    async def _monitor(self) -> None:
        while True:
            remaining = self.idle_timeout - (self.clock() - self.last_activity)
            if remaining <= 0:
                raise LiveError("idle_timeout")
            await asyncio.sleep(min(CHECK_INTERVAL, remaining))
            if self.clock() - self.last_activity >= self.idle_timeout:
                raise LiveError("idle_timeout")
            await self.check()
            await self.credits.check_live(self.user_id, self.id)

    async def _read_client(self) -> None:
        while True:
            message = await receive_client(self.websocket)
            async with self.lock:
                if not self.ready or not self.accepting or self.upstream is None:
                    raise LiveError("invalid_frame")
                frame = client_frame(message, self.pending_tools, self.setup.manual_activity)
                self.ingress.admit(self.clock(), frame.audio_bytes)
                self._track_client_frame(frame)
                try:
                    async with asyncio.timeout(FRAME_TIMEOUT):
                        await self.upstream.send(encode(frame.content))
                except (TimeoutError, OSError, WebSocketException):
                    raise LiveError("provider_unavailable") from None
                self.last_activity = self.clock()

    def _track_client_frame(self, frame: ClientFrame) -> None:
        kind = frame.realtime_kind
        if kind in {"text", "audioStreamEnd", "activityEnd"} or "clientContent" in frame.content:
            if self.explicit_turns >= HEADROOM_TURNS:
                raise LiveError("rate_limited")
            self.explicit_turns += 1
        if kind == "activityStart":
            if self.activity_open:
                raise LiveError("invalid_frame")
            self.activity_open = True
        if kind == "activityEnd":
            if not self.activity_open:
                raise LiveError("invalid_frame")
            self.activity_open = False
        if kind == "audio" and self.setup.manual_activity and not self.activity_open:
            raise LiveError("invalid_frame")
        if frame.tool_ids:
            for tool_id in frame.tool_ids:
                del self.pending_tools[tool_id]
            if self.turn_epoch == self.client_epoch:
                self.turn_epoch += 1
        self.client_epoch += 1

    async def _read_provider(self) -> None:
        escaped_key = json.dumps(self.target.credential.key.get_secret_value())[1:-1]
        async with self.connect(self.target.url, self.target.credential.key) as upstream:
            self.upstream = upstream
            self.setup_attempted = True
            async with asyncio.timeout(FRAME_TIMEOUT):
                await upstream.send(encode(self.target.upstream_setup))
                raw = await upstream.recv()
            first = decode(raw, MAX_PROVIDER_FRAME, "provider_protocol_error")
            if (
                set(first) != {"setupComplete"}
                or not isinstance(first["setupComplete"], dict)
                or escaped_key in encode(first)
            ):
                raise LiveError("provider_protocol_error")
            self.ready = True
            self.last_activity = self.clock()
            await self._send_client(first)
            while True:
                frame = decode(await upstream.recv(), MAX_PROVIDER_FRAME, "provider_protocol_error")
                if "error" in frame or escaped_key in encode(frame):
                    raise LiveError("provider_unavailable")
                outgoing = {
                    key: value
                    for key, value in frame.items()
                    if key
                    in {
                        "serverContent",
                        "toolCall",
                        "toolCallCancellation",
                        "usageMetadata",
                        "goAway",
                        "voiceActivity",
                    }
                }
                if not outgoing:
                    continue
                self.last_activity = self.clock()
                async with self.lock:
                    update_tools(outgoing, self.pending_tools, self.setup.tools)
                    await self._track_provider_frame(outgoing)
                    if "goAway" in outgoing:
                        self.accepting = False
                await self._send_client(outgoing)
                if "goAway" in outgoing:
                    raise LiveError("provider_go_away")

    async def _track_provider_frame(self, frame: dict[str, object]) -> None:
        content = frame.get("serverContent", {})
        if not isinstance(content, dict):
            raise LiveError("provider_protocol_error")
        saw_turn = "toolCall" in frame or bool(
            {"modelTurn", "interrupted", "generationComplete"} & content.keys()
        )
        if saw_turn and self.turn_epoch is None:
            self.turn_epoch = self.client_epoch
        if content.get("turnComplete") is not True:
            if "usageMetadata" in frame and self.turn_epoch is None:
                self.turn_epoch = self.client_epoch
            return
        report = usage_report(frame.get("usageMetadata"))
        if report is None or self.turn_epoch is None:
            self.uncertain = True
            self.accepting = False
            raise LiveError("usage_unverified")
        self.completed_epoch = self.turn_epoch
        self.turn_epoch = None
        self.explicit_turns = max(0, self.explicit_turns - 1)
        self.unclassified_input += report.unclassified_input
        self.unclassified_output += report.unclassified_output
        self.has_reported_turn = True
        turn_upper = {}
        for unit in LIVE_UNITS:
            self.totals[unit] += report.confirmed[unit]
            gap = (
                report.unclassified_input
                if unit in {UsageUnit.INPUT_TOKEN, UsageUnit.AUDIO_INPUT_TOKEN}
                else report.unclassified_output
            )
            turn_upper[unit] = report.confirmed[unit] + gap
            self.at_risk[unit] += turn_upper[unit]
        await self.credits.checkpoint_live(
            self.user_id,
            self.id,
            self.totals,
            unclassified=(self.unclassified_input, self.unclassified_output),
        )
        if any(
            self.at_risk[unit] > self.authorized[unit]
            or turn_upper[unit] > self.target.turn_ceiling[unit]
            for unit in LIVE_UNITS
        ):
            self.accepting = False
            raise LiveError("spending_cap")
        desired = self.target.remaining_headroom(self.at_risk)
        try:
            if desired != self.authorized:
                await self.credits.extend_live(self.user_id, self.id, desired)
        except CreditError:
            self.accepting = False
            raise
        self.authorized = desired

    async def _send_client(self, frame: dict[str, object]) -> None:
        try:
            async with asyncio.timeout(FRAME_TIMEOUT):
                await self.websocket.send_text(encode(frame))
        except TimeoutError:
            raise LiveError("client_backpressure") from None

    async def _finalize(self) -> None:
        try:
            async with asyncio.timeout(8):
                if not self.started:
                    await self.credits.cancel_before_start(self.user_id, self.id)
                elif self.setup_attempted and (
                    self.uncertain
                    or self.unclassified_input > 0
                    or self.unclassified_output > 0
                    or not self.has_reported_turn
                    or self.turn_epoch is not None
                    or self.client_epoch != self.completed_epoch
                    or bool(self.pending_tools)
                ):
                    await self.credits.mark_live_pending(self.user_id, self.id)
                else:
                    await self.credits.settle(self.user_id, self.id, self.totals)
        except (CreditError, SQLAlchemyError, TimeoutError, OSError):
            _LOG.warning("live_accounting_pending", extra={"inference_id": str(self.id)})


def live_error(error: Exception) -> LiveError:
    if isinstance(error, LiveError):
        return error
    if isinstance(error, InvalidCredential):
        return LiveError("session_ended")
    if isinstance(error, CreditError):
        if str(error) == "model_not_found":
            return LiveError("model_unavailable")
        if str(error) == "live_session_inactive":
            return LiveError("deadline")
        if str(error) == "inactive_user":
            return LiveError("session_ended")
        if str(error) in CLOSE_USER_ERRORS:
            return LiveError(str(error))
        return LiveError("live_unavailable")
    return LiveError("live_unavailable")


CLOSE_USER_ERRORS = {
    "feature_disabled",
    "insufficient_credits",
    "spending_cap",
    "live_session_active",
    "rate_limited",
}
