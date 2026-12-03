from threading import Lock
from uuid import UUID

from uuid6 import uuid7

_uuid7_lock = Lock()


def new_uuid7() -> UUID:
    """Generate an RFC 9562 UUID that sorts in generation order within this process."""
    with _uuid7_lock:
        return uuid7()
