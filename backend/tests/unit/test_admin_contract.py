import pytest
from pydantic import ValidationError

from app.control.schemas import Adjustment, Starter


def test_admin_microcredit_amounts_support_exact_browser_strings_and_existing_integers() -> None:
    amount = 9_000_000_000_000_000_000
    assert Starter(amount_microcredits=amount, expiry_days=None).amount_microcredits == amount
    assert (
        Starter.model_validate(
            {"amount_microcredits": str(amount), "expiry_days": None}
        ).amount_microcredits
        == amount
    )
    assert (
        Adjustment.model_validate(
            {"amount_microcredits": str(-amount), "reason": "correct ledger"}
        ).amount_microcredits
        == -amount
    )


@pytest.mark.parametrize("invalid", ["9000000000000000001", "1.0", "1e6", " 1 ", 1.0, True])
def test_admin_microcredit_amounts_reject_out_of_range_and_noninteger_values(invalid) -> None:
    with pytest.raises(ValidationError):
        Adjustment.model_validate({"amount_microcredits": invalid, "reason": "correct ledger"})
