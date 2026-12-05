# Dialo Cloud backend

**Product status:** Dialo Cloud is deprecated due to high response latency and has no planned release. Android uses BYOK.

Dialo Cloud is a FastAPI modular monolith with PostgreSQL, SQLAlchemy 2.0 async and Alembic. `app/api` owns the HTTP routes, `app/core` owns configuration and HTTP infrastructure, and `app/db` owns the engine and session factory. `app/auth` owns Google identity, RBAC, device sessions and account lifecycle. Authentication can be configured independently of local operational probes. [Implementation plan](PLAN.md) · [Authentication contracts](docs/authentication.md) · [Admin control plane](docs/admin-control-plane.md) · [Android and provider contract review](docs/contract-review.md)

## Windows PowerShell setup

Use Python 3.12 and either Docker Desktop with Compose or a disposable native PostgreSQL 17 instance. Run the examples from the repository root unless indicated otherwise.

```powershell
py -3.12 -m venv backend/.venv
Set-Location backend
$python = '.\.venv\Scripts\python.exe'
& $python -m pip install --require-hashes --only-binary=:all: -r requirements-dev.lock
& $python -m pip check
Copy-Item .env.example .env
```

Replace both `replace-with-local-password` placeholders in `.env` with the same unique URL-safe local password. The example uses loopback port `55432`. Set `DIALO_ENVIRONMENT` in the process environment to choose `local`, `test` or `production`. Local mode is the default and reads `.env` in the current directory. Process environment values take precedence. Test and production read process settings only.

### Local PostgreSQL and API

From `backend/`, start the PostgreSQL service, apply the baseline, and start the API. PostgreSQL listens on the loopback interface. Its Compose volume retains local data across restarts. The Docker-dependent commands require a working Linux Docker engine.

```powershell
docker compose up -d --wait postgres
& $python -m alembic upgrade head
& $python -m app
```

In a second shell, check both endpoints. `PORT` overrides `8080`; `DIALO_HOST` defaults to `127.0.0.1` on the host. Local mode serves OpenAPI at `/openapi.json` and interactive docs at `/docs`.

```powershell
Invoke-RestMethod http://127.0.0.1:8080/healthz
Invoke-RestMethod http://127.0.0.1:8080/readyz
```

| Endpoint | Behavior |
| --- | --- |
| `GET /healthz` | `200` with `{"status":"ok"}` while the app is serving, including when PostgreSQL is down |
| `GET /readyz` | `200` with `{"status":"ready"}` after a bounded `SELECT 1`; `503` with error code `database_unavailable` if PostgreSQL cannot respond |

HTTP errors have the shape `{"error":{"code":"not_found","message":"Not Found","request_id":"…"}}`. Send one canonical, hyphenated UUIDv4 or UUIDv7 in `X-Request-ID` to correlate requests. The server normalizes it to lowercase or generates a UUIDv4 when the supplied header is missing, duplicated or invalid. Responses include `X-Request-ID`, and errors also carry it in the body. Logs contain timestamps, severity, event, request ID, method, route template, status and duration. The logger excludes raw URLs, headers, bodies, SQL parameters and exception text.

### Native PostgreSQL fallback

If Docker Desktop reports `DockerDesktop/Wsl/CommandTimedOut` or the `dockerDesktopLinuxEngine` pipe is missing, `docker info --format '{{.ServerVersion}}'` checks the daemon and `docker compose config --quiet` checks Compose syntax without it. Use the native fallback or run the Docker checks on GitHub Actions while the local engine is unavailable.

Use PostgreSQL 17's `initdb`, `pg_ctl` and `createdb` from its `bin` directory. This example starts a fresh cluster on loopback beside any existing PostgreSQL installation. Choose an unused port, and keep the cluster and its credentials local. For an API development cluster, use `dialo_dev` in place of `dialo_test`, choose `55432` or update the port in `.env`, and set `.env` to the generated password. The API and migration commands above apply to either local startup method.

```powershell
$dialoPgBin = 'C:\Program Files\PostgreSQL\17\bin'
$dialoPgRoot = Join-Path ([IO.Path]::GetTempPath()) ('dialo-pg-' + [guid]::NewGuid().ToString('N'))
$dialoPgPort = 55433
$dialoPgPassword = [guid]::NewGuid().ToString('N')
New-Item -ItemType Directory -Path $dialoPgRoot | Out-Null
$dialoPwFile = Join-Path $dialoPgRoot 'init-password'
Set-Content -LiteralPath $dialoPwFile -Value $dialoPgPassword -Encoding ascii
try {
    & "$dialoPgBin\initdb.exe" -D "$dialoPgRoot\data" -U dialo_test -A scram-sha-256 "--pwfile=$dialoPwFile" --encoding=UTF8 --locale=C
    if ($LASTEXITCODE -ne 0) { throw 'initdb failed' }
} finally {
    Remove-Item -LiteralPath $dialoPwFile
}
& "$dialoPgBin\pg_ctl.exe" -D "$dialoPgRoot\data" -l "$dialoPgRoot\server.log" -o "-h 127.0.0.1 -p $dialoPgPort" -w start
if ($LASTEXITCODE -ne 0) { throw 'pg_ctl start failed' }
$previousPgPassword = $env:PGPASSWORD
try {
    $env:PGPASSWORD = $dialoPgPassword
    & "$dialoPgBin\createdb.exe" -h 127.0.0.1 -p $dialoPgPort -U dialo_test dialo_test
    if ($LASTEXITCODE -ne 0) { throw 'createdb failed' }
} finally {
    $env:PGPASSWORD = $previousPgPassword
}
$env:DIALO_TEST_DATABASE_URL = "postgresql+asyncpg://dialo_test:${dialoPgPassword}@127.0.0.1:$dialoPgPort/dialo_test"
```

When finished, stop the cluster you created with `& "$dialoPgBin\pg_ctl.exe" -D "$dialoPgRoot\data" -m fast -w stop` and clear the test database environment variable with `Remove-Item Env:DIALO_TEST_DATABASE_URL`.

## Quality checks and isolated integration tests

```powershell
& $python -m ruff check .
& $python -m ruff format --check .
& $python -m mypy app
& $python -m pytest
```

With `DIALO_TEST_DATABASE_URL` unset, pytest skips the live PostgreSQL tests and reports the skip count. To use the disposable PostgreSQL Compose service, run the following from `backend/`. This path needs a working Docker engine. Its temporary data lives separately from the development database.

```powershell
$env:DIALO_TEST_DB_PASSWORD = [guid]::NewGuid().ToString('N')
docker compose --profile test up -d --wait postgres-test
$env:DIALO_TEST_DATABASE_URL = "postgresql+asyncpg://dialo_test:$($env:DIALO_TEST_DB_PASSWORD)@127.0.0.1:55433/dialo_test"
```

With either test cluster, require the integration tests and run the suite. The fixture only accepts the literal loopback address, an explicit port and the dedicated `dialo_test` role and database. The migration test checks the connected role and database before writing. Use a disposable cluster that you own and keep database tunnels closed for this test. The test performs real upgrades, a repeat upgrade, a downgrade and a final upgrade to head.

```powershell
$env:DIALO_REQUIRE_POSTGRES_TESTS = '1'
& $python -m pytest
Remove-Item Env:DIALO_REQUIRE_POSTGRES_TESTS
```

`pyproject.toml` specifies direct dependencies and quality tools. The hash-pinned lock files record the resolved runtime and development dependencies for Python 3.12. Production installs `requirements.lock`; checkout setup and CI install `requirements-dev.lock`. To refresh pins, use `pip-tools` 7.7.0 in a separate Python 3.12 tooling environment and run the following from `backend/`. Add `--upgrade` when refreshing all pins.

```powershell
pip-compile --generate-hashes --strip-extras --allow-unsafe --pip-args '--only-binary=:all:' -o requirements.lock pyproject.toml
pip-compile --generate-hashes --strip-extras --allow-unsafe --pip-args '--only-binary=:all:' -c requirements.lock --extra dev -o requirements-dev.lock pyproject.toml
```

## Database configuration and migrations

Set `DIALO_DATABASE_URL` to a `postgresql://` or `postgresql+asyncpg://` URL with role, host and database. Percent-encode special characters in credentials. Put TLS and timeout settings in dedicated variables. Use an untracked `.env` locally and a runtime secret source for production.

| Setting | Default and purpose |
| --- | --- |
| `DIALO_APP_NAME`, `DIALO_APP_VERSION`, `DIALO_LOG_LEVEL` | `Dialo Cloud`, `0.1.0`, `INFO` |
| `DIALO_DATABASE_TLS` | `verify-full` uses system trust, validates the certificate and checks its hostname. `require` encrypts without certificate verification. Explicit `disable` is accepted in all environments but sends database traffic unencrypted; use only on a trusted isolated network. Verified TLS remains the production recommendation. |
| `DIALO_DB_TLS_CA_FILE` | Optional CA PEM path for the database trust store. Mount it read-only for containers. |
| `DIALO_DB_CONNECT_TIMEOUT`, `DIALO_DB_COMMAND_TIMEOUT`, `DIALO_DB_LOCK_TIMEOUT` | `5`, `15`, `5` seconds for connect, statement/driver command and PostgreSQL lock acquisition |
| `DIALO_DB_POOL_SIZE`, `DIALO_DB_POOL_OVERFLOW`, `DIALO_DB_POOL_TIMEOUT` | `3` pooled connections, `0` overflow, `3` seconds to obtain a slot under contention |
| `DIALO_READINESS_TIMEOUT` | `2` seconds for the probe, including checkout and query |
| `DIALO_PROVIDER_ENCRYPTION_KEY` | Required in local and production; strict base64 for 32 random bytes, kept separate from OAuth/JWT keys |
| `DIALO_PROVIDER_ENCRYPTION_KEY_VERSION` | Active encryption key version; defaults to `1` |
| `DIALO_PROVIDER_ENCRYPTION_OTHER_KEYS` | Optional JSON object of authorized older key versions for decryption during a controlled key rotation |

Engine construction is lazy with respect to connections. FastAPI lifespan owns the engine and disposes it on shutdown. Session dependencies release the session and roll back open transactions when the request finishes. Application code controls commit boundaries. Alembic uses its own short-lived engine with `NullPool` and the same TLS and timeout policy.

Run migrations from `backend/` with local settings. Revision `0001_baseline` establishes the empty baseline. Revision `0002_identity` creates `users`, `user_sessions`, `refresh_credentials`, and `used_auth_challenges`. Downgrading below `0002_identity` drops those tables and their data. Database migration jobs use database settings independently of API signing credentials. Future schema changes belong in new revisions reviewed against `Base.metadata`.

```powershell
& $python -m alembic upgrade head
& $python -m alembic current
& $python -m alembic upgrade head --sql
# In a disposable local database only:
& $python -m alembic downgrade base
& $python -m alembic upgrade head
```

Use `app.core.identifiers.new_uuid7` as the callable default for future UUID primary keys with SQLAlchemy `Uuid(as_uuid=True)`. It returns an RFC 9562 UUID for PostgreSQL's native `uuid` type on Python 3.12. The maintained `uuid6` generator and a process-local lock preserve increasing generation order within one process, including concurrent callers. The embedded timestamp can advance during bursts or clock regressions. Across processes and hosts, use a separate creation timestamp and a tie-breaker when exact event ordering matters. [RFC 9562](https://www.rfc-editor.org/rfc/rfc9562.html#section-5.7) · [uuid6](https://pypi.org/project/uuid6/)

### Supabase connectivity

| Mode | Phase 1 guidance |
| --- | --- |
| Local PostgreSQL | A dedicated loopback instance or isolated Compose network may explicitly use `DIALO_DATABASE_TLS=disable`. |
| Supabase direct | Use the dashboard's direct URL on `5432` with verified TLS. Check IPv6 or IPv4 add-on reachability from the deployment network. This is the preferred candidate for migration jobs. |
| Supabase shared session pooler | Use the dashboard's session URL on `5432` for IPv4 networks. Its role includes the project reference. Supabase documents support for prepared statements in this mode. |
| Supabase transaction poolers | Phase 1 rejects the known Supabase `6543` URLs. The shared transaction pooler does not support prepared statements, and SQLAlchemy's asyncpg dialect still prepares statements when its cache is disabled. Dedicated PgBouncer transaction mode has separate configuration and validation requirements. |

Direct and session URL parsing and TLS configuration are tested locally. Managed connectivity, project certificate trust, network reachability, DB roles and connection budgets require controlled pre-deployment validation. Budget the sum of `pool_size + overflow` per worker and instance plus migration and operational connections. Use distinct least-privilege roles for runtime and migrations. [Supabase connection modes](https://supabase.com/docs/guides/database/connecting-to-postgres) · [Supabase TLS](https://supabase.com/docs/guides/platform/ssl-enforcement) · [SQLAlchemy asyncpg prepared statements](https://docs.sqlalchemy.org/en/20/dialects/postgresql.html#prepared-statement-cache)

## Docker and CI

Run from `backend/` with the local Compose password set. These image and runtime commands need Docker. The API container binds `0.0.0.0` internally and Compose publishes it on loopback port `58080`. The image defaults to production configuration when run outside Compose, reads the runtime `PORT`, and runs as UID/GID `10001`.

```powershell
docker compose --profile app build api
docker compose --profile app up -d --wait
docker compose exec -T api python -m alembic upgrade head
Invoke-RestMethod http://127.0.0.1:58080/readyz
docker compose exec -T api id -u
```

The backend GitHub Actions workflow runs the quality and migration tests with its own PostgreSQL service and builds and probes the container on a GitHub-hosted Linux runner. The Docker job checks the runtime UID and the transition from readiness `200` to `503` after stopping its database, while liveness stays `200`. Consult the PR checks for current results. Supabase, provider endpoints and deployment remain outside Phase 1 validation. [Backend workflow](../.github/workflows/backend-ci.yml)

## Provider catalogue

See [dynamic provider onboarding, encrypted credential operations and migration](docs/catalogue.md).

## Credit accounting

PostgreSQL supplies effective billing policy. Fresh installations authorize zero
starter credits and zero upstream spend. After migrating, use **Admin → Settings &
flags** to set approved credit grants, quotas, and spending caps. Environment
configuration supplies database and infrastructure settings, including Compose and
Cloud Run deployment settings. [Billing configuration and migration](docs/credits.md)

## Chat gateway

See [chat request and streaming contracts](docs/chat-gateway.md).

## Live gateway

See [Gemini Live protocol, budgets, and smoke testing](docs/live-gateway.md).

## Image gateway

See [image requests, model eligibility, and billing](docs/image-gateway.md).

## Cloud history and tracing

See [consent, history, trace ingestion, access auditing, and retention](docs/history-tracing.md). Apply the new database migration with `python -m alembic upgrade head`.
