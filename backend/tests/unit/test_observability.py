from datetime import UTC, datetime, timedelta
from uuid import uuid4

import pytest
from pydantic import ValidationError

from app.observability.schemas import PreferencesPatch, TraceBatch
from app.observability.service import parse_trace_context, redact


def test_redacts_credentials_bearer_tokens_and_otp_values():
    text = "Bearer abc.def api_key=sk-secret OTP: 123456 password=hunter2"
    redacted = redact(text)
    assert "abc.def" not in redacted
    assert "sk-secret" not in redacted
    assert "123456" not in redacted
    assert "hunter2" not in redacted


def test_preferences_patch_requires_at_least_one_non_null_value():
    with pytest.raises(ValidationError):
        PreferencesPatch()
    with pytest.raises(ValidationError):
        PreferencesPatch(history_enabled=None)
    assert PreferencesPatch(history_enabled=False).history_enabled is False


def test_trace_batch_rejects_cycles_and_accepts_clock_skewed_spans():
    trace_id = uuid4()
    first = uuid4()
    second = uuid4()
    with pytest.raises(ValidationError):
        TraceBatch.model_validate(
            {
                "spans": [
                    {"trace_id": trace_id, "span_id": first, "parent_span_id": second, "name": "a"},
                    {"trace_id": trace_id, "span_id": second, "parent_span_id": first, "name": "b"},
                ]
            }
        )

    now = datetime.now(UTC)
    parsed = TraceBatch.model_validate(
        {
            "spans": [
                {
                    "trace_id": trace_id,
                    "span_id": first,
                    "name": "clock.skew",
                    "started_at": now.isoformat(),
                    "ended_at": (now - timedelta(seconds=1)).isoformat(),
                }
            ]
        }
    )
    assert parsed.spans[0].ended_at < parsed.spans[0].started_at


def test_invalid_trace_context_is_replaced_without_rejecting_request():
    trace_id, parent_id = parse_trace_context(["invalid"], ["also-invalid"])
    assert trace_id.version == 7
    assert parent_id is None


def test_redaction_covers_quoted_assignments_token_shapes_and_otp_phrases():
    text = '{"password": "two words"}; your verification code is 592704; sk-project-ABCDEFGHIJKLMN'
    redacted = redact(text)
    assert "two words" not in redacted
    assert "592704" not in redacted
    assert "sk-project" not in redacted
