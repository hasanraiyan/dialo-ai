# Dialo Credits

Apply migration `0004_credits`. A wallet uses integer microcredits, with 1,000,000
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

Set the same `DIALO_CREDITS__...` configuration on every API instance.

| Setting | Default | Effect |
| --- | --- | --- |
| `STARTER_MICROCREDITS` | 0 | Initial grant for new users |
| `STARTER_EXPIRY_DAYS` | None | Optional expiry for the initial grant |
| `USER_REQUESTS_PER_MINUTE` | 60 | Per-account UTC fixed window |
| `MODEL_REQUESTS_PER_MINUTE` | 600 | Shared per-model UTC fixed window |
| `CAPABILITY_REQUESTS_PER_MINUTE` | 300 | Shared per-capability UTC fixed window |
| `GLOBAL_CAP_USD` | 0 | Cumulative global provider spend cap |
| `PROVIDER_CAPS_USD` | Empty | JSON map of provider ID to cumulative USD cap |
| `RECONCILIATION_GRACE_SECONDS` | 300 | Allowance after the hard inference deadline for an authoritative result |
| `RECOVERY_INTERVAL` | 30 | Seconds between stale-hold recovery passes |

Both positive caps must be configured before authorizing a request. A cap accounts
for settled provider costs, active holds and unreconciled provider exposure.
Caps are cumulative. Raising them increases the authorized spend ceiling.

The super-admin `configure_starter` service appends an audited policy that supersedes
the environment defaults for subsequent registrations. Configure adjustments through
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
