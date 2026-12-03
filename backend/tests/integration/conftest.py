from os import environ

import pytest

from app.core.config import Settings
from tests.postgres_fixtures import isolated_url


@pytest.fixture(scope="module")
def integration_settings() -> Settings:
    url = environ.get("DIALO_TEST_DATABASE_URL")
    if not url:
        if environ.get("DIALO_REQUIRE_POSTGRES_TESTS") == "1":
            pytest.fail("DIALO_TEST_DATABASE_URL is required for PostgreSQL integration tests.")
        pytest.skip("DIALO_TEST_DATABASE_URL is unset (see backend README).")
    try:
        return Settings(
            environment="test",
            database_url=isolated_url(url),
            database_tls="disable",
            db_connect_timeout=3,
            db_command_timeout=1,
            db_lock_timeout=0.5,
        )
    except ValueError as exc:
        pytest.fail(str(exc), pytrace=False)
