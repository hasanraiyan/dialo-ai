from decimal import Decimal
from re import fullmatch
from typing import Annotated

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, PlainSerializer


def exact_cap(value: object) -> Decimal:
    if isinstance(value, Decimal):
        amount = value
    elif type(value) is int or (
        isinstance(value, str)
        and fullmatch(r"[0-9]{1,20}(?:\.[0-9]{1,20})?(?:[eE][+-]?[0-9]{1,2})?", value)
    ):
        amount = Decimal(value)
    else:
        raise ValueError("Use an exact, nonnegative USD amount.")
    if not amount.is_finite() or amount.is_signed():
        raise ValueError("Use an exact, nonnegative USD amount.")
    return amount


Cap = Annotated[
    Decimal,
    Field(ge=0, max_digits=20, decimal_places=10),
    BeforeValidator(exact_cap, json_schema_input_type=str | int),
    PlainSerializer(
        lambda amount: format(amount.normalize(), "f"), return_type=str, when_used="json"
    ),
]

SUBUNITS = 1_000_000
DEFAULT_STARTER_MICROCREDITS = 5 * SUBUNITS  # $5 starter grant (1_000_000 microcredits = $1)
MAX_SUBUNITS = 9_000_000_000_000_000_000
MAX_UNITS = 1_000_000_000_000


class CreditSettings(BaseModel):
    """Process-level controls for reconciliation and its background worker."""

    model_config = ConfigDict(extra="ignore", hide_input_in_errors=True)

    recovery_interval: int = Field(default=30, ge=10, le=300)
    reconciliation_grace_seconds: int = Field(default=300, ge=60, le=3600)
