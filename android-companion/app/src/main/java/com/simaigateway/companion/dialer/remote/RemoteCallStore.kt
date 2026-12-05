package com.simaigateway.companion.dialer.remote

import android.content.Context
import com.simaigateway.companion.dialer.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class StoredRemoteCall(
    val request: RemoteCallRequest,
    val snapshot: RemoteCallSnapshot,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("request", request.toJson())
        .put("snapshot", snapshot.toJson())

    companion object {
        fun fromJson(o: JSONObject): StoredRemoteCall = StoredRemoteCall(
            request = RemoteCallRequest.fromJson(o.getJSONObject("request")),
            snapshot = RemoteCallSnapshot.fromJson(o.getJSONObject("snapshot")),
        )
    }
}

interface RemoteCallStorageBackend {
    fun load(): List<StoredRemoteCall>
    fun save(records: List<StoredRemoteCall>)
}

class EncryptedRemoteCallStorage(private val file: File) : RemoteCallStorageBackend {
    override fun load(): List<StoredRemoteCall> {
        if (!file.exists()) return emptyList()
        return try {
            val raw = SecretStore.open(file.readText()) ?: "[]"
            val arr = JSONArray(raw)
            (0 until arr.length()).map { StoredRemoteCall.fromJson(arr.getJSONObject(it)) }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun save(records: List<StoredRemoteCall>) {
        try {
            val arr = JSONArray().apply { records.forEach { put(it.toJson()) } }
            file.writeText(SecretStore.seal(arr.toString()))
        } catch (_: Throwable) {
        }
    }
}

/**
 * Durable local store for remote call requests, execution states, and idempotency keys.
 * Supports both Android encrypted persistence and in-memory backends for unit testing.
 */
class RemoteCallStore(private val backend: RemoteCallStorageBackend? = null) {
    private val records = LinkedHashMap<String, StoredRemoteCall>()
    private val idempotencyIndex = HashMap<String, String>()
    private var loaded = backend == null

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        val items = backend?.load().orEmpty()
        records.clear()
        idempotencyIndex.clear()
        for (item in items) {
            records[item.request.callId] = item
            item.request.idempotencyKey?.let { idempotencyIndex[it] = item.request.callId }
        }
        loaded = true
    }

    @Synchronized
    fun upsert(record: StoredRemoteCall) {
        ensureLoaded()
        records[record.request.callId] = record
        record.request.idempotencyKey?.let { idempotencyIndex[it] = record.request.callId }
        trimAndPersist()
    }

    @Synchronized
    fun updateSnapshot(callId: String, transform: (RemoteCallSnapshot) -> RemoteCallSnapshot): StoredRemoteCall? {
        ensureLoaded()
        val existing = records[callId] ?: return null
        val updated = existing.copy(snapshot = transform(existing.snapshot))
        records[callId] = updated
        trimAndPersist()
        return updated
    }

    @Synchronized
    fun get(callId: String): StoredRemoteCall? {
        ensureLoaded()
        return records[callId]
    }

    @Synchronized
    fun findByIdempotencyKey(key: String?): StoredRemoteCall? {
        if (key.isNullOrBlank()) return null
        ensureLoaded()
        val callId = idempotencyIndex[key] ?: return null
        return records[callId]
    }

    @Synchronized
    fun listAll(): List<StoredRemoteCall> {
        ensureLoaded()
        return records.values.sortedByDescending { it.request.createdAtMs }
    }

    @Synchronized
    fun listQueued(): List<StoredRemoteCall> {
        ensureLoaded()
        return records.values
            .filter { it.snapshot.status == RemoteCallStatus.QUEUED }
            .sortedBy { it.request.createdAtMs }
    }

    @Synchronized
    fun listUnfinished(): List<StoredRemoteCall> {
        ensureLoaded()
        return records.values.filter { !it.snapshot.status.isTerminal }
    }

    /**
     * Reconciles non-terminal calls after a process restart so ambiguous executions
     * are not silently retried.
     */
    @Synchronized
    fun reconcileOnRestart(nowMs: Long = System.currentTimeMillis()): List<StoredRemoteCall> {
        ensureLoaded()
        val reconciled = ArrayList<StoredRemoteCall>()
        for ((callId, item) in records.entries.toList()) {
            val status = item.snapshot.status
            if (status.isTerminal) continue
            val next = when {
                item.request.isExpired(nowMs) && (status == RemoteCallStatus.QUEUED || status == RemoteCallStatus.AWAITING_APPROVAL || status == RemoteCallStatus.ACCEPTED) ->
                    item.copy(
                        snapshot = item.snapshot.copy(
                            status = RemoteCallStatus.EXPIRED,
                            phoneState = PhoneState.IDLE,
                            agentState = AgentState.STOPPED,
                            endedAtMs = nowMs,
                            failureCode = "expired_on_restart",
                            failureMessage = "Call request expired while the app was not running.",
                            updatedAtMs = nowMs,
                        )
                    )
                status == RemoteCallStatus.DIALING || status == RemoteCallStatus.RINGING || status == RemoteCallStatus.IN_PROGRESS || status == RemoteCallStatus.FINALIZING ->
                    item.copy(
                        snapshot = item.snapshot.copy(
                            status = RemoteCallStatus.INTERRUPTED,
                            phoneState = PhoneState.DISCONNECTED,
                            agentState = AgentState.STOPPED,
                            endedAtMs = nowMs,
                            failureCode = "process_restarted",
                            failureMessage = "Execution was interrupted by an app or device restart.",
                            updatedAtMs = nowMs,
                        )
                    )
                else -> item
            }
            if (next !== item) {
                records[callId] = next
                reconciled.add(next)
            }
        }
        if (reconciled.isNotEmpty()) trimAndPersist()
        return reconciled
    }

    private fun trimAndPersist() {
        if (records.size > MAX_STORED_CALLS) {
            val toRemove = records.values
                .filter { it.snapshot.status.isTerminal }
                .sortedBy { it.request.createdAtMs }
                .take(records.size - MAX_STORED_CALLS)
            for (item in toRemove) {
                records.remove(item.request.callId)
                item.request.idempotencyKey?.let { key ->
                    if (idempotencyIndex[key] == item.request.callId) idempotencyIndex.remove(key)
                }
            }
        }
        backend?.save(records.values.toList())
    }

    companion object {
        private const val MAX_STORED_CALLS = 200
        @Volatile private var sharedInstance: RemoteCallStore? = null

        fun shared(ctx: Context): RemoteCallStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: RemoteCallStore(
                    EncryptedRemoteCallStorage(File(ctx.applicationContext.filesDir, "remote_calls.enc"))
                ).also { sharedInstance = it }
            }
    }
}
