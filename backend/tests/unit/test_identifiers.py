from concurrent.futures import ThreadPoolExecutor
from time import time_ns
from uuid import RFC_4122, UUID

from app.core.identifiers import new_uuid7


def test_uuid7_format_variant_timestamp_and_order() -> None:
    start = time_ns() // 1_000_000
    values = [new_uuid7() for _ in range(8)]
    end = time_ns() // 1_000_000

    assert values == sorted(set(values))
    for value in values:
        assert value.version == 7
        assert value.variant == RFC_4122
        assert UUID(str(value)) == value
        # The implementation may advance the timestamp during a burst.
        assert start - 1 <= value.int >> 80 <= end + 1000


def test_uuid7_generation_across_threads() -> None:
    with ThreadPoolExecutor(max_workers=4) as executor:
        values = list(executor.map(lambda _: new_uuid7(), range(100)))
    assert len({value.int >> 80 for value in values}) == 100
