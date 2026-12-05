from decimal import Decimal

import pytest
from pydantic import TypeAdapter, ValidationError

from app.control.schemas import Starter
from app.core.config import load_settings
from app.credits.config import DEFAULT_STARTER_MICROCREDITS, SUBUNITS, Cap


@pytest.mark.parametrize(
    "value", [True, 0.1, "-0", "-1", "NaN", "Infinity", " 1", "0.00000000001", "10000000000"]
)
def test_caps_reject_inexact_or_out_of_range_values(value: object) -> None:
    with pytest.raises(ValidationError):
        TypeAdapter(Cap).validate_python(value)


def test_policy_values_round_trip_exactly() -> None:
    cap = TypeAdapter(Cap)
    assert cap.dump_python(cap.validate_python("1E-10"), mode="json") == "0.0000000001"
    assert cap.validate_python("9999999999.9999999999") == Decimal("9999999999.9999999999")
    assert (
        Starter.model_validate(
            {"amount_microcredits": "9000000000000000000", "expiry_days": None}
        ).amount_microcredits
        == 9_000_000_000_000_000_000
    )
    for value in (True, "-0", "9000000000000000001", "1.0"):
        with pytest.raises(ValidationError):
            Starter.model_validate({"amount_microcredits": value, "expiry_days": None})


def test_deprecated_billing_environment_values_have_no_effect(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setenv("DIALO_ENVIRONMENT", "test")
    monkeypatch.setenv(
        "DIALO_DATABASE_URL", "postgresql+asyncpg://dialo_test@127.0.0.1:55433/dialo_test"
    )
    monkeypatch.setenv("DIALO_CREDITS__STARTER_MICROCREDITS", "9000000000000000000")
    monkeypatch.setenv("DIALO_CREDITS__GLOBAL_CAP_USD", "99")
    monkeypatch.setenv("DIALO_CREDITS__PROVIDER_CAPS_USD", '{"unknown":"99"}')
    monkeypatch.setenv("DIALO_CREDITS__USER_REQUESTS_PER_MINUTE", "1000000")
    monkeypatch.setenv("DIALO_CREDITS__RECOVERY_INTERVAL", "45")
    assert load_settings().credits.model_dump() == {
        "recovery_interval": 45,
        "reconciliation_grace_seconds": 300,
    }


def test_default_starter_grant_is_five_dollars() -> None:
    assert DEFAULT_STARTER_MICROCREDITS == 5 * SUBUNITS == 5_000_000
