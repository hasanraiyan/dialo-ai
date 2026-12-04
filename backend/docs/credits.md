# Dialo Credits

Run `python -m alembic upgrade head` from `backend/`. A wallet uses integer microcredits, with 1,000,000
microcredits per credit. The public API returns those integers as decimal strings
to preserve precision in JavaScript. Usage sums the pinned rates across all units
and rounds up once to the next microcredit. Provider spend uses exact USD decimals
at the provider unit rate. Each request references the immutable catalogue version,
including its effective credit rates, USD rates and markups. Historical settlement
always uses that version. Operators can build price rates with
`Price.from_provider_cost`, which multiplies the provider rate by its markup and
the explicitly supplied credits-per-USD conversion. It rounds the resulting unit
quote up to catalogue precision before publishing.

## Policy and operations

Open **Admin → Settings & flags → Credit and billing policy** as a Super Admin.
PostgreSQL's `runtime_config` row defines the effective policy across replicas.
Settings and flags share an optimistic version. Save with an audit reason and
review the latest version after a conflict. Missing or invalid policy blocks new
grants and managed inference. An existing session can still inspect its wallet.

| Setting | Default | Effect |
| --- | --- | --- |
| Starter microcredits | 0 | One initial grant for a new user |
| Starter expiry days | None | Optional expiry 1–3,650 days from grant time |
| User requests per minute | 60 | Per-account UTC fixed window |
| Model requests per minute | 600 | Shared per-model UTC fixed window |
| Capability requests per minute | 300 | Shared per-capability UTC fixed window |
| Global USD cap | 0 | Cumulative global provider spend cap |
| Provider USD caps | Empty | Cumulative cap for each configured provider ID |

Both caps must be positive before a request is authorized. A missing provider cap
also denies spend. Caps account for settled provider costs, active holds, and
unreconciled provider exposure across the lifetime of those budget rows. There
is no periodic reset. Rate limits accept 1–1,000,000 requests per scope per fixed
UTC minute. Use feature flags to disable a capability. PostgreSQL increments the
rate windows in the same transaction as the reservation.

The signup transaction reads the starter grant and expiry under a shared lock on
the policy row. A concurrent edit either commits before signup selects its policy
or waits for it to finish. The wallet lock and unique starter ledger entry prevent
duplicates. A zero grant records a zero-value registration marker. Existing wallets
and expirations are preserved. Starter edits append to the existing policy history.
Configure adjustments through
`app.credits.wallet.adjust` with an authenticated operator, target user, signed
microcredit amount and reason. Both services accept the caller's transaction. The
adjustment ledger records the actor, target, amount, reason and time. An adjustment
can deduct only unreserved funds. Starter grants run in the registration transaction
and have a unique ledger constraint. Accounts registered before the migration can
open a zero-balance wallet and receive operator grants.

Allocation consumes the soonest-expiring eligible grants first, followed by
non-expiring grants. Expiry is recorded when the wallet is next accessed. A hold
preserves the funds already allocated to it. Any unused expired portion is written
off when that hold finishes.

## Migration and rollout

1. Before deploying, back up PostgreSQL, record the previously approved caps,
   starter grant and quota values, and drain old application instances. Use the
   database migration role to run `python -m alembic upgrade head`.
2. Revision `0011_persist_billing_policy` preserves previously saved settings and
   seeds missing fields with the defaults above. It copies the latest recorded
   starter policy into the singleton and keeps its history. It leaves wallets,
   grants, spend, reservations and ledger entries in place. The migration does
   not read deployment environment variables or infer approved caps from old
   budget projections. Deployments using only legacy environment caps will deny
   spending until a Super Admin approves new persisted values.
3. Remove `DIALO_CREDITS__STARTER_MICROCREDITS`, `DIALO_CREDITS__STARTER_EXPIRY_DAYS`,
   `DIALO_CREDITS__GLOBAL_CAP_USD`, `DIALO_CREDITS__PROVIDER_CAPS_USD`, and the three
   `DIALO_CREDITS__*_REQUESTS_PER_MINUTE` inputs. Move live session duration and
   history and trace retention to settings and remove `DIALO_LIVE_TIMEOUT_SECONDS`,
   `DIALO_HISTORY_RETENTION_DAYS`, and `DIALO_TRACE_RETENTION_DAYS`. Keep the process
   recovery and grace settings under `DIALO_CREDITS__RECOVERY_INTERVAL` and
   `DIALO_CREDITS__RECONCILIATION_GRACE_SECONDS`, plus connection and credential secrets.
4. Review effective values, spend and outstanding holds in the dashboard. Apply
   the explicitly approved values with a reason. Verify the audit record and
   settings from another instance before resuming provider traffic. For an incorrect
   setting, apply a corrected policy through a fresh version. Restore a missing or
   invalid singleton from a verified database backup or an audited operator repair
   during maintenance, then verify before reopening traffic.
5. For rollback, drain the API before running
   `python -m alembic downgrade 0010_encrypted_provider_secrets`. The downgrade removes
   the starter fields from the singleton. Starter history and the updated settings
   JSON remain. Keep retired environment allowances removed so the older binary's
   fallback cannot authorize a grant or additional spend. Alembic downgrade does
   not reverse previously authorized grants or inference.

## Gateway contract

1. Call `Credits.reserve` with a new UUIDv7, the authenticated user, catalogue model,
   capability, a bounded maximum for all expected billable units and a hard duration.
   The call commits the credit, provider budget, rate counters and live lease together.
2. Call `Credits.start` exactly once before contacting the provider. Start rejects a
   reused or expired reservation. Enforce the returned hard stop deadline and cancel
   the upstream request on timeout. If the upstream has yet to be started, use
   `cancel_before_start` to release the hold.
3. For live sessions call `extend_live` with a cumulative ceiling before forwarding
   the next chunk. Stop forwarding on refusal and account for work already in flight
   within the previous hold. One live lease per user coordinates across replicas.
4. Call `settle` with final verified units after success or partial failure, including
   explicit zero counts where confirmed. Replays of the same settlement return the
   original charge. A conflicting replay is rejected. Missing or uncertain usage
   enters pending reconciliation. Incomplete verified totals are saved without
   charging. Use `mark_unknown` to attach the upstream request ID when available.

An overrun charges the user at most their held credits. The full verified provider
cost still counts toward both caps. The accounting service does not send provider traffic.

Admission, dispatch and Live extensions read the latest policy under a shared lock.
Policy writes take that lock exclusively. Reservations lock their user wallet and
then the global and provider budget rows in that order across replicas. A reduction
below spent plus reserved blocks new spend and may stop ongoing requests at their
next authorization check. It never changes a reservation's pinned price or held
amount. Settlement, refunds and recovery use the already locked accounting rows
and continue even if the policy becomes unavailable.

Recovery runs on startup and periodically while the API is active. Expired unstarted
holds are released. For started or uncertain work, recovery waits until the deadline
plus grace, then releases the user's credits and retains the estimated provider
exposure against both caps. The record stays pending for reconciliation. An operator
can supply verified final counts with an audit reason. If the user hold has already
been released, late reconciliation records provider cost and leaves the wallet intact.

`GET /api/v1/wallet`, `GET /api/v1/usage` and `GET /api/v1/credit-transactions`
require a valid bearer session and return the owner's data. History routes accept
`limit` and `before` cursor parameters. Provider cost, internal margin and operator
audit notes stay private.
