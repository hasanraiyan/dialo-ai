"""Verify Dialo webhook signatures against the original HTTP request body."""

import hashlib
import hmac
import re
import time

_SIGNATURE = re.compile(r"t=([0-9]{1,16}),v1=([0-9a-f]{64})")


def verify_webhook(
    body: bytes,
    header: str,
    secret: str,
    *,
    tolerance: int = 300,
    now: float | None = None,
) -> bool:
    if tolerance < 0 or not secret:
        return False
    match = _SIGNATURE.fullmatch(header)
    if match is None:
        return False
    timestamp, received = match.groups()
    if abs((time.time() if now is None else now) - int(timestamp)) > tolerance:
        return False
    expected = hmac.new(
        secret.encode(), timestamp.encode() + b"." + body, hashlib.sha256
    )
    return hmac.compare_digest(expected.hexdigest(), received)
