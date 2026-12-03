package com.simaigateway.companion.dialer

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

internal object PersonalMemoryStore {
    const val MAX_NOTE_LENGTH = 16_000
    const val MAX_DESCRIPTION_LENGTH = 80
    const val MAX_PROFILE_LENGTH = 2_000
    private const val MAX_NOTES = 25
    private val extensions = setOf("md", "txt", "log", "ini", "c", "h", "cpp", "hpp", "py", "kt", "java",
        "js", "jsx", "ts", "tsx", "html", "htm", "css", "scss", "json", "xml", "yaml", "yml", "toml",
        "csv", "sh", "sql", "rs", "go")
    private val notePath = Regex("(?:[a-z0-9][a-z0-9_-]{0,31}/){0,3}[a-z0-9][a-z0-9_-]{0,31}\\.[a-z0-9]{1,4}")

    fun supportsExtension(extension: String): Boolean = extension in extensions
    private val mutableInvalidation = MutableStateFlow(0L)
    val invalidation = mutableInvalidation.asStateFlow()

    data class Note(val description: String, val markdown: String)

    data class Snapshot(
        val enabled: Boolean = false,
        val revision: Long = 0,
        val profile: String = "",
        val notes: Map<String, Note> = emptyMap(),
    ) {
        fun index(): String = notes.toSortedMap().entries.joinToString("\n", prefix = "# Memory Index\n") {
            "- [${it.key}](/user/memories/${it.key}): ${it.value.description}"
        }
    }

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "personal-memory.v1"))

    @Synchronized
    fun read(context: Context): Snapshot {
        val encrypted = try {
            file(context).readFully().toString(Charsets.UTF_8)
        } catch (missing: FileNotFoundException) {
            val directory = context.noBackupFilesDir
            val files = directory.list() ?: throw missing
            if ("personal-memory.v1" !in files && "personal-memory.v1.bak" !in files) {
                // An interrupted first write has no committed base to recover.
                val unfinished = File(directory, "personal-memory.v1.new")
                if ("personal-memory.v1.new" !in files || unfinished.delete()) return Snapshot()
            }
            throw missing
        }
        val data = JSONObject(checkNotNull(SecretStore.open(encrypted)) { "Personal memory could not be opened." })
        val profile = when (val stored = data.get("profile")) {
            is String -> stored
            is JSONObject -> stored.keys().asSequence().sorted().joinToString("\n") { key ->
                "- **${key.replace('_', ' ')}:** ${stored.getString(key)}"
            }
            else -> error("Personal profile could not be opened.")
        }
        val notes = data.getJSONObject("notes")
        return Snapshot(
            enabled = data.getBoolean("enabled"),
            revision = data.getLong("revision"),
            profile = profile,
            notes = notes.keys().asSequence().associateWith { path ->
                val note = notes.getJSONObject(path)
                Note(note.getString("description"), note.getString("markdown"))
            }
        )
    }

    /** Each edit commits its data, revision, and index inputs through one atomic file. */
    @Synchronized
    fun update(
        context: Context,
        expectedRevision: Long,
        beforeInvalidation: (Long) -> Unit = {},
        edit: (Snapshot) -> Snapshot,
    ): Snapshot {
        val previous = read(context)
        require(previous.revision == expectedRevision) { "Memory changed. Review the latest version before saving." }
        val updated = edit(previous)
        if (updated == previous) return previous
        val next = updated.copy(revision = previous.revision + 1)
        val notes = JSONObject()
        next.notes.forEach { (path, note) ->
            notes.put(path, JSONObject().put("description", note.description).put("markdown", note.markdown))
        }
        val data = JSONObject().put("enabled", next.enabled).put("revision", next.revision)
            .put("profile", next.profile).put("notes", notes)
        val bytes = SecretStore.seal(data.toString()).toByteArray(Charsets.UTF_8)
        val destination = file(context)
        val stream = destination.startWrite()
        try {
            stream.write(bytes)
            destination.finishWrite(stream)
        } catch (failure: Exception) {
            destination.failWrite(stream)
            throw failure
        }
        check(destination.readFully().contentEquals(bytes)) { "Personal memory could not be saved." }
        if (previous.enabled && (!next.enabled || (previous.profile.isNotBlank() && previous.profile != next.profile) ||
                previous.notes.any { next.notes[it.key] != it.value })) {
            val generation = mutableInvalidation.value + 1
            beforeInvalidation(generation)
            mutableInvalidation.value = generation
        }
        return next
    }

    fun setProfile(state: Snapshot, markdown: String): Snapshot {
        require(markdown.length <= MAX_PROFILE_LENGTH &&
            markdown.none { it.isISOControl() && it !in "\n\r\t" }) {
            "Use up to $MAX_PROFILE_LENGTH characters in profile.md."
        }
        return state.copy(profile = markdown)
    }

    fun setNote(state: Snapshot, path: String, note: Note?, creating: Boolean = false): Snapshot {
        require(notePath.matches(path) && supportsExtension(path.substringAfterLast('.')) &&
            path.substringAfterLast('/') != "index.md") {
            "Use a supported text or source file path, such as notes.md, settings.ini, or app.ts."
        }
        require(!creating || path !in state.notes) { "That file already exists." }
        if (note == null) return state.copy(notes = state.notes - path)
        require(note.description.isNotBlank() && note.description.length <= MAX_DESCRIPTION_LENGTH &&
            note.description.none(Char::isISOControl)) { "Enter a one-line description of up to $MAX_DESCRIPTION_LENGTH characters." }
        require(note.markdown.length <= MAX_NOTE_LENGTH &&
            note.markdown.none { it.isISOControl() && it !in "\n\r\t" }) {
            "The note can contain up to $MAX_NOTE_LENGTH characters."
        }
        require(path in state.notes || state.notes.size < MAX_NOTES) { "Memory files are full." }
        require(state.notes.keys.none { it.startsWith("$path/") || path.startsWith("$it/") }) {
            "An existing file conflicts with that folder path."
        }
        return state.copy(notes = state.notes + (path to note))
    }
}
