package com.simaigateway.companion.dialer.filesystem

import android.content.Context
import com.simaigateway.companion.dialer.SecretStore
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class MigrationReport(
    val alreadyMigrated: Boolean,
    val memoryEnabled: Boolean,
    val migratedProfile: Boolean,
    val migratedNotesCount: Int,
    val migratedWorkspacesCount: Int,
    val migratedWorkspaceFilesCount: Int,
)

/**
 * Lossless, idempotent, crash-safe migration from legacy `personal-memory.v1` and `assistant_workspaces` `.ws` files.
 */
class FileMigration(
    private val noBackupDir: File,
    private val filesDir: File,
    private val backend: FileBackend,
    private val storage: AtomicStorage = AndroidAtomicStorage,
    private val legacyOpen: (String) -> String? = { SecretStore.open(it) },
    private val threadIdResolver: (String) -> String = { it },
) {
    constructor(context: Context, backend: FileBackend) : this(
        noBackupDir = context.noBackupFilesDir,
        filesDir = context.filesDir,
        backend = backend,
        storage = AndroidAtomicStorage,
        legacyOpen = { SecretStore.open(it) },
    )

    private data class StagedMemory(
        val enabled: Boolean,
        val profile: String,
        val notes: Map<String, Pair<String, String>>, // relativePath -> (description, markdown)
    )

    private data class StagedWorkspace(
        val threadId: String,
        val files: Map<String, Pair<String, String>>, // relativePath -> (description, content)
    )

    private fun markerFile(): File = File(File(noBackupDir, "vfs"), "migration.v1.done")

    fun migrateIfNeeded(): MigrationReport {
        val marker = markerFile()
        if (marker.exists()) {
            return MigrationReport(
                alreadyMigrated = true,
                memoryEnabled = backend.isMemoryEnabled(),
                migratedProfile = false,
                migratedNotesCount = 0,
                migratedWorkspacesCount = 0,
                migratedWorkspaceFilesCount = 0,
            )
        }

        // Phase 1: Read and validate all legacy sources without modifying them.
        val legacyMemoryFile = File(noBackupDir, "personal-memory.v1")
        val stagedMemory = readLegacyMemory(legacyMemoryFile)

        val workspacesDir = File(filesDir, "assistant_workspaces")
        val legacyWsFiles = if (workspacesDir.isDirectory) {
            workspacesDir.listFiles { f -> f.isFile && f.name.endsWith(".ws") }?.sortedBy { it.name } ?: emptyList()
        } else {
            emptyList()
        }
        val stagedWorkspaces = legacyWsFiles.map { readLegacyWorkspace(it) }

        // Phase 2: Stage all records into VFS backend and verify counts & SHA-256 hashes.
        val expectedHashes = mutableListOf<Triple<NamespaceKey, String, String>>() // (ns, path, sha256)
        var migratedProfile = false
        var notesCount = 0
        if (stagedMemory != null) {
            backend.setMemoryEnabled(stagedMemory.enabled)
            if (stagedMemory.enabled) {
                backend.setAutoLearnState(AutoLearnState.NEEDS_CHOICE)
            }

            val profileBytes = stagedMemory.profile.toByteArray(Charsets.UTF_8)
            backend.writeFile(
                namespace = NamespaceKey.User,
                canonicalPath = VfsPath.PROFILE_PATH,
                contentBytes = profileBytes,
                description = "Personal profile",
                creating = false,
                expectedRevision = null,
                operationId = "migrate:user:profile",
            )
            expectedHashes.add(Triple(NamespaceKey.User, VfsPath.PROFILE_PATH, sha256(profileBytes)))
            migratedProfile = true

            stagedMemory.notes.forEach { (relPath, pair) ->
                val canonical = "${Mount.USER.rootPath}/memories/$relPath"
                val bytes = pair.second.toByteArray(Charsets.UTF_8)
                backend.writeFile(
                    namespace = NamespaceKey.User,
                    canonicalPath = canonical,
                    contentBytes = bytes,
                    description = pair.first,
                    creating = false,
                    expectedRevision = null,
                    operationId = "migrate:user:note:$relPath",
                )
                expectedHashes.add(Triple(NamespaceKey.User, canonical, sha256(bytes)))
                notesCount++
            }
        }

        var wsFilesCount = 0
        for (ws in stagedWorkspaces) {
            val ns = NamespaceKey.Workspace(ws.threadId)
            ws.files.forEach { (relPath, pair) ->
                val canonical = "${Mount.WORKSPACE.rootPath}/$relPath"
                val bytes = pair.second.toByteArray(Charsets.UTF_8)
                backend.writeFile(
                    namespace = ns,
                    canonicalPath = canonical,
                    contentBytes = bytes,
                    description = pair.first,
                    creating = false,
                    expectedRevision = null,
                    operationId = "migrate:ws:${ws.threadId}:$relPath",
                )
                expectedHashes.add(Triple(ns, canonical, sha256(bytes)))
                wsFilesCount++
            }
        }

        // Phase 3: Verify every staged record's existence and content hash.
        for ((ns, path, expectedHash) in expectedHashes) {
            val entry = backend.getEntry(ns, path)
                ?: throw VfsException(VfsError.IO_ERROR, "Migration verification failed: missing $path")
            val actualBytes = backend.readBytes(ns, entry.fileId)
            if (sha256(actualBytes) != expectedHash) {
                throw VfsException(VfsError.IO_ERROR, "Migration verification failed: hash mismatch on $path")
            }
        }

        // Phase 4: Atomically mark committed, then retire legacy copies.
        val commitPayload = JSONObject()
            .put("version", 1)
            .put("notes", notesCount)
            .put("workspaces", stagedWorkspaces.size)
            .put("workspaceFiles", wsFilesCount)
            .toString()
            .toByteArray(Charsets.UTF_8)
        storage.write(marker, commitPayload)

        retireLegacyFile(legacyMemoryFile)
        for (wsFile in legacyWsFiles) {
            retireLegacyFile(wsFile)
        }

        return MigrationReport(
            alreadyMigrated = false,
            memoryEnabled = stagedMemory?.enabled ?: backend.isMemoryEnabled(),
            migratedProfile = migratedProfile,
            migratedNotesCount = notesCount,
            migratedWorkspacesCount = stagedWorkspaces.size,
            migratedWorkspaceFilesCount = wsFilesCount,
        )
    }

    private fun readLegacyMemory(file: File): StagedMemory? {
        val bak = File(file.parentFile, "${file.name}.bak")
        if (!file.exists() && !bak.exists()) return null
        val raw = storage.read(file)
            ?: throw VfsException(VfsError.IO_ERROR, "Legacy personal-memory.v1 exists but could not be read.")
        val opened = legacyOpen(String(raw, Charsets.UTF_8))
            ?: throw VfsException(VfsError.IO_ERROR, "Legacy personal-memory.v1 could not be decrypted.")
        val data = try {
            JSONObject(opened)
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Legacy personal-memory.v1 JSON is corrupted.", e)
        }
        val profile = when (val stored = data.get("profile")) {
            is String -> stored
            is JSONObject -> stored.keys().asSequence().sorted().joinToString("\n") { key ->
                "- **${key.replace('_', ' ')}:** ${stored.getString(key)}"
            }
            else -> throw VfsException(VfsError.IO_ERROR, "Legacy personal profile format is invalid.")
        }
        val notesObj = data.getJSONObject("notes")
        val notes = linkedMapOf<String, Pair<String, String>>()
        val keys = notesObj.keys()
        while (keys.hasNext()) {
            val path = keys.next()
            val note = notesObj.getJSONObject(path)
            notes[path] = note.getString("description") to note.getString("markdown")
        }
        return StagedMemory(
            enabled = data.getBoolean("enabled"),
            profile = profile,
            notes = notes,
        )
    }

    private fun readLegacyWorkspace(file: File): StagedWorkspace {
        val safeId = file.name.removeSuffix(".ws")
        val threadId = threadIdResolver(safeId)
        val raw = storage.read(file)
            ?: throw VfsException(VfsError.IO_ERROR, "Legacy workspace ${file.name} could not be read.")
        val opened = legacyOpen(String(raw, Charsets.UTF_8))
            ?: throw VfsException(VfsError.IO_ERROR, "Legacy workspace ${file.name} could not be decrypted.")
        val data = try {
            JSONObject(opened)
        } catch (e: Exception) {
            throw VfsException(VfsError.IO_ERROR, "Legacy workspace ${file.name} JSON is corrupted.", e)
        }
        val filesObj = data.optJSONObject("files") ?: JSONObject()
        val files = linkedMapOf<String, Pair<String, String>>()
        val keys = filesObj.keys()
        while (keys.hasNext()) {
            val path = keys.next()
            val item = filesObj.getJSONObject(path)
            files[path] = item.optString("description") to item.optString("content")
        }
        return StagedWorkspace(threadId = threadId, files = files)
    }

    private fun retireLegacyFile(file: File) {
        if (file.exists()) {
            val retired = File(file.parentFile, "${file.name}.migrated")
            if (retired.exists()) retired.delete()
            file.renameTo(retired)
        }
        file.parentFile?.let { dir ->
            File(dir, "${file.name}.bak").delete()
            File(dir, "${file.name}.new").delete()
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
