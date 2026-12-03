package com.simaigateway.companion.dialer

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

internal object ThreadWorkspaceStore {
    const val MAX_FILE_LENGTH = 32_000
    const val MAX_DESCRIPTION_LENGTH = 120
    private const val MAX_FILES = 25
    private val workspacePath = Regex("(?:[A-Za-z0-9][A-Za-z0-9._-]{0,31}/){0,3}[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private val mutableInvalidation = MutableStateFlow(0L)
    val invalidation = mutableInvalidation.asStateFlow()

    data class Entry(val description: String, val content: String)

    data class Snapshot(
        val revision: Long = 0,
        val files: Map<String, Entry> = emptyMap(),
    )

    private fun directory(context: Context) = File(context.filesDir, "assistant_workspaces")

    private fun file(context: Context, threadId: String): AtomicFile {
        val safeId = threadId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        return AtomicFile(File(directory(context), "$safeId.ws"))
    }

    @Synchronized
    fun read(context: Context, threadId: String): Snapshot {
        val target = file(context, threadId)
        val encrypted = try {
            target.readFully().toString(Charsets.UTF_8)
        } catch (_: FileNotFoundException) {
            return Snapshot()
        }
        val data = JSONObject(checkNotNull(SecretStore.open(encrypted)) { "Workspace could not be opened." })
        val filesObj = data.optJSONObject("files") ?: JSONObject()
        return Snapshot(
            revision = data.optLong("revision", 0L),
            files = filesObj.keys().asSequence().associateWith { path ->
                val item = filesObj.getJSONObject(path)
                Entry(item.optString("description"), item.optString("content"))
            }
        )
    }

    @Synchronized
    fun update(
        context: Context,
        threadId: String,
        expectedRevision: Long,
        edit: (Snapshot) -> Snapshot,
    ): Snapshot {
        val previous = read(context, threadId)
        require(previous.revision == expectedRevision) { "Workspace changed. Read the file again." }
        val updated = edit(previous)
        if (updated == previous) return previous
        val next = updated.copy(revision = previous.revision + 1)
        val filesObj = JSONObject()
        next.files.forEach { (path, entry) ->
            filesObj.put(path, JSONObject().put("description", entry.description).put("content", entry.content))
        }
        val data = JSONObject().put("revision", next.revision).put("files", filesObj)
        val dir = directory(context)
        if (!dir.isDirectory) dir.mkdirs()
        val bytes = SecretStore.seal(data.toString()).toByteArray(Charsets.UTF_8)
        val destination = file(context, threadId)
        val stream = destination.startWrite()
        try {
            stream.write(bytes)
            destination.finishWrite(stream)
        } catch (failure: Exception) {
            destination.failWrite(stream)
            throw failure
        }
        check(destination.readFully().contentEquals(bytes)) { "Workspace could not be saved." }
        mutableInvalidation.value++
        return next
    }

    fun setFile(state: Snapshot, path: String, entry: Entry?, creating: Boolean = false): Snapshot {
        require(workspacePath.matches(path) && !path.contains("..")) {
            "Use a valid relative path under /workspace/, such as app.py or src/main.c."
        }
        require(!creating || path !in state.files) { "That workspace file already exists." }
        if (entry == null) return state.copy(files = state.files - path)
        require(entry.description.length <= MAX_DESCRIPTION_LENGTH && entry.description.none(Char::isISOControl)) {
            "Use a one-line description of up to $MAX_DESCRIPTION_LENGTH characters."
        }
        require(entry.content.length <= MAX_FILE_LENGTH && entry.content.none { it.isISOControl() && it !in "\n\r\t" }) {
            "Workspace files can contain up to $MAX_FILE_LENGTH characters."
        }
        require(path in state.files || state.files.size < MAX_FILES) { "Workspace file limit reached ($MAX_FILES)." }
        require(state.files.keys.none { it.startsWith("$path/") || path.startsWith("$it/") }) {
            "An existing file conflicts with that folder path."
        }
        return state.copy(files = state.files + (path to entry))
    }

    @Synchronized
    fun delete(context: Context, threadId: String) {
        val dir = directory(context)
        val safeId = threadId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val base = File(dir, "$safeId.ws")
        AtomicFile(base).delete()
        File(dir, "$safeId.ws.bak").delete()
        File(dir, "$safeId.ws.new").delete()
        mutableInvalidation.value++
    }
}
