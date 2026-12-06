package com.simaigateway.companion.dialer.remote

/**
 * Exclusive per-device execution lock for remotely executed calls and local AI calls.
 * Enforces the V1 rule: at most one remotely executed telephone call per device at a time.
 */
object CallExecutionLock {
    enum class OwnerType {
        REMOTE_AI,
        REMOTE_NATIVE,
        LOCAL_AI,
    }

    data class LockHolder(
        val callId: String,
        val ownerType: OwnerType,
        val acquiredAtMs: Long,
    )

    private var holder: LockHolder? = null

    @Synchronized
    fun tryAcquire(callId: String, ownerType: OwnerType, nowMs: Long = System.currentTimeMillis()): Boolean {
        val current = holder
        if (current != null) {
            return current.callId == callId
        }
        holder = LockHolder(callId = callId, ownerType = ownerType, acquiredAtMs = nowMs)
        return true
    }

    @Synchronized
    fun release(callId: String): Boolean {
        val current = holder ?: return false
        if (current.callId != callId) return false
        holder = null
        return true
    }

    @Synchronized
    fun isLocked(): Boolean = holder != null

    @Synchronized
    fun isLockedBy(callId: String): Boolean = holder?.callId == callId

    @Synchronized
    fun currentOwner(): LockHolder? = holder

    @Synchronized
    internal fun reset() {
        holder = null
    }
}
