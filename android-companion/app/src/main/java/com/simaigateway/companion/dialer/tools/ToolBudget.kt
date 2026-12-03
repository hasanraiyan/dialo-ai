package com.simaigateway.companion.dialer.tools

/**
 * Bounded per-turn call budget shared by the gateway and the runtimes.
 *
 * Discovery calls (list/search/load) and domain executions are counted separately so that discovery
 * rounds cannot starve real work, with an absolute ceiling over both. Starting targets from Issue #7:
 * discovery 6, domain 12, total 20. These are limits, not measured facts.
 */
class ToolBudget(
    val discoveryMax: Int = DEFAULT_DISCOVERY_MAX,
    val domainMax: Int = DEFAULT_DOMAIN_MAX,
    val totalMax: Int = DEFAULT_TOTAL_MAX,
    /** Upper bound for the estimated tokens of all schemas loaded in one session. */
    val schemaTokenMax: Int = DEFAULT_SCHEMA_TOKEN_MAX,
) {
    var discoveryCalls = 0; private set
    var domainCalls = 0; private set
    val totalCalls get() = discoveryCalls + domainCalls

    @Synchronized fun tryDiscovery(): Boolean {
        if (discoveryCalls >= discoveryMax || totalCalls >= totalMax) return false
        discoveryCalls++
        return true
    }

    @Synchronized fun tryDomain(): Boolean {
        if (domainCalls >= domainMax || totalCalls >= totalMax) return false
        domainCalls++
        return true
    }

    /** Starts a new user turn: counters reset, loaded-schema accounting is owned by the gateway. */
    @Synchronized fun resetTurn() {
        discoveryCalls = 0
        domainCalls = 0
    }

    companion object {
        const val DEFAULT_DISCOVERY_MAX = 6
        const val DEFAULT_DOMAIN_MAX = 12
        const val DEFAULT_TOTAL_MAX = 20
        const val DEFAULT_SCHEMA_TOKEN_MAX = 8_000
    }
}
