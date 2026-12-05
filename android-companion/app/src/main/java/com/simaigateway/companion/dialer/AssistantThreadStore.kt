package com.simaigateway.companion.dialer

import android.content.Context
import android.util.AtomicFile
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class ChatRunStatus { RUNNING, WAITING, APPLYING, COMPLETED, FAILED, CANCELLED }

internal data class ChatInterrupt(
    val proposalId: String,
    val callId: String,
    val kind: String,
    val payload: JSONObject,
    val toolId: String? = null,
    val payloadHash: String? = null,
)

internal data class ChatRun(
    val id: String,
    val attemptId: String,
    val status: ChatRunStatus,
    val selection: AiSelection,
    val rounds: Int = 0,
    val interrupt: ChatInterrupt? = null,
    val memoryForgetGen: Long? = null,
)

internal data class ChatThread(
    val id: String,
    val updatedAt: Long = 0,
    val checkpointId: String = "",
    val messages: List<ChatMsg> = emptyList(),
    val turns: List<Turn> = emptyList(),
    val summary: String = "",
    val compactedTurns: Int = 0,
    val run: ChatRun? = null,
    val previousRuns: List<ChatRun> = emptyList(),
    val generatedTitle: String? = null,
    val customTitle: String? = null,
    val titleRequested: Boolean = false,
) {
    fun copyableReplyIds(): Set<String> {
        val states = (previousRuns + listOfNotNull(run)).associate { it.id to it.status }
        val seenRuns = mutableSetOf<String>()
        var seenLegacyReply = false

        return buildSet {
            for (message in messages.asReversed()) {
                if (message.isUser) {
                    seenLegacyReply = false
                    continue
                }
                val canCopy = message.role == "assistant" && !message.streaming &&
                    !message.error && message.proposal == null && message.text.isNotBlank()
                val runId = message.runId
                if (runId == null) {
                    if (canCopy && !seenLegacyReply) {
                        seenLegacyReply = true
                        add(message.id)
                    }
                } else if (seenRuns.add(runId) && canCopy) {
                    val status = states[runId]
                    if (status == null || status == ChatRunStatus.COMPLETED) add(message.id)
                }
            }
        }
    }

    companion object { const val MAX_TITLE_LENGTH = 75 }

    val title: String get() = customTitle ?: generatedTitle
        ?: messages.firstOrNull { it.isUser }?.text?.lineSequence()?.firstOrNull()?.take(MAX_TITLE_LENGTH)
        ?: "New chat"
}

internal class AssistantThreadStore(context: Context) {
    private val appContext = context.applicationContext
    private val directory = File(context.filesDir, "assistant_threads")
    private val selection = context.getSharedPreferences("assistant_threads", Context.MODE_PRIVATE)

    fun selectedId(): String? = selection.getString("selected", null)
    fun select(id: String) { selection.edit().putString("selected", id).apply() }

    fun readAll(): List<ChatThread> = directory.listFiles { file -> file.name.endsWith(".chat") }
        .orEmpty().mapNotNull { runCatching { read(it) }.getOrNull() }

    fun write(thread: ChatThread) {
        if (!directory.isDirectory) directory.mkdirs()
        check(directory.isDirectory)
        val bytes = SecretStore.seal(encode(thread).toString()).toByteArray(Charsets.UTF_8)
        val file = AtomicFile(File(directory, "${thread.id}.chat"))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        check(file.readFully().contentEquals(bytes)) { "Chat checkpoint could not be saved" }
    }

    fun delete(id: String): Boolean {
        val base = File(directory, "$id.chat")
        AtomicFile(base).delete()
        VirtualFileSystem.getInstance(appContext).deleteThreadWorkspace(id)
        ThreadWorkspaceStore.delete(appContext, id)
        return listOf(base, File(directory, "$id.chat.bak"), File(directory, "$id.chat.new")).none { it.exists() }
    }

    private fun read(file: File): ChatThread {
        val json = JSONObject(checkNotNull(SecretStore.open(AtomicFile(file).readFully().toString(Charsets.UTF_8))))
        return ChatThread(
            id = json.getString("id"),
            updatedAt = json.getLong("updated"),
            checkpointId = json.getString("checkpoint"),
            messages = json.getJSONArray("messages").decode(::readMessage),
            turns = json.getJSONArray("turns").decode(::readTurn),
            summary = json.optString("summary"),
            compactedTurns = json.optInt("compacted"),
            run = json.optJSONObject("run")?.let(::readRun),
            previousRuns = json.optJSONArray("previous_runs")?.decode(::readRun).orEmpty(),
            generatedTitle = json.optString("title").takeIf { it.isNotBlank() },
            titleRequested = json.optBoolean("title_requested"),
            customTitle = json.optString("custom_title").takeIf { it.isNotBlank() }
        )
    }

    private fun encode(thread: ChatThread): JSONObject = JSONObject()
        .put("id", thread.id).put("updated", thread.updatedAt).put("checkpoint", thread.checkpointId)
        .put("messages", JSONArray().apply { thread.messages.forEach { put(writeMessage(it)) } })
        .put("turns", JSONArray().apply { thread.turns.forEach { put(writeTurn(it)) } })
        .put("summary", thread.summary).put("compacted", thread.compactedTurns)
        .put("title", thread.generatedTitle).put("title_requested", thread.titleRequested)
        .put("custom_title", thread.customTitle)
        .put("run", thread.run?.let(::writeRun))
        .put("previous_runs", JSONArray().apply { thread.previousRuns.forEach { put(writeRun(it)) } })

    private fun readRun(value: JSONObject): ChatRun = ChatRun(
        value.getString("id"),
        value.getString("attempt"),
        ChatRunStatus.valueOf(value.getString("status")),
        AiSelection(value.getString("provider"), value.getString("model")),
        value.getInt("rounds"),
        value.optJSONObject("interrupt")?.let {
            ChatInterrupt(
                proposalId = it.getString("proposal"),
                callId = it.getString("call"),
                kind = it.getString("kind"),
                payload = it.getJSONObject("payload"),
                toolId = it.optString("tool_id").takeIf { s -> s.isNotBlank() },
                payloadHash = it.optString("payload_hash").takeIf { s -> s.isNotBlank() },
            )
        },
        value.optLong("memory_forget_gen", -1L).takeIf { it >= 0L },
    )

    private fun writeRun(run: ChatRun): JSONObject = JSONObject()
        .put("id", run.id).put("attempt", run.attemptId).put("status", run.status.name)
        .put("provider", run.selection.providerId).put("model", run.selection.model)
        .put("rounds", run.rounds).put("interrupt", run.interrupt?.let {
            JSONObject().put("proposal", it.proposalId).put("call", it.callId)
                .put("kind", it.kind).put("payload", it.payload)
                .apply {
                    it.toolId?.let { id -> put("tool_id", id) }
                    it.payloadHash?.let { h -> put("payload_hash", h) }
                }
        })
        .apply { run.memoryForgetGen?.let { put("memory_forget_gen", it) } }

    private fun writeMessage(message: ChatMsg): JSONObject = JSONObject()
        .put("id", message.id).put("role", message.role).put("text", message.text).put("error", message.error).put("run", message.runId)
        .put("image", writeImage(message.image))
        .put("file", writeFile(message.file))
        .put("tool", message.tool?.let {
            JSONObject().put("id", it.id).put("name", it.name).put("args", it.args).put("result", it.result).put("status", it.status.name)
        })
        .put("proposal", message.proposal?.let {
            JSONObject().put("id", it.id).put("kind", it.kind).put("title", it.title).put("detail", it.detail)
                .put("status", it.status.name).put("number", it.number).put("goal", it.goal).put("approved", it.approvedPayload)
        })

    private fun readMessage(json: JSONObject): ChatMsg = ChatMsg(
        id = json.getString("id"), role = json.getString("role"), text = json.optString("text"), error = json.optBoolean("error"),
        runId = json.optString("run").takeIf { json.has("run") },
        image = readImage(json.optJSONObject("image")),
        file = readFile(json.optJSONObject("file")),
        tool = json.optJSONObject("tool")?.let {
            ToolStep(it.getString("id"), it.getString("name"), it.getString("args"),
                it.optString("result").takeIf { _ -> it.has("result") }, ToolStatus.valueOf(it.getString("status")))
        },
        proposal = json.optJSONObject("proposal")?.let {
            Proposal(it.getString("id"), it.getString("kind"), it.getString("title"), it.getString("detail"),
                ProposalStatus.valueOf(it.getString("status")), it.optString("number"), it.optString("goal"), it.optJSONObject("approved"))
        }
    )

    private fun writeImage(image: ChatImageReference?): JSONObject? = image?.let {
        JSONObject().put("id", it.fileId.value).put("revision", it.revision.value).put("name", it.name)
    }

    private fun readImage(json: JSONObject?): ChatImageReference? = json?.let {
        ChatImageReference(
            com.simaigateway.companion.dialer.filesystem.FileId(it.getString("id")),
            com.simaigateway.companion.dialer.filesystem.FileRevision(it.getString("revision")),
            it.getString("name"),
        )
    }

    private fun writeFile(file: ChatFileReference?): JSONObject? = file?.let {
        JSONObject().put("path", it.path).put("id", it.fileId.value).put("revision", it.revision.value).put("name", it.name)
    }

    private fun readFile(json: JSONObject?): ChatFileReference? = json?.let {
        ChatFileReference(
            it.getString("path"),
            com.simaigateway.companion.dialer.filesystem.FileId(it.getString("id")),
            com.simaigateway.companion.dialer.filesystem.FileRevision(it.getString("revision")),
            it.getString("name"),
        )
    }

    private fun writeTurn(turn: Turn): JSONObject = when (turn) {
        is Turn.User -> JSONObject().put("role", "user").put("text", turn.text)
            .put("image", writeImage(turn.image)).put("file", writeFile(turn.file))
        is Turn.Model -> JSONObject().put("role", "model").put("text", turn.text).put("calls", JSONArray().apply {
            turn.calls.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("args", it.args).put("raw", it.raw)) }
        })
        is Turn.ToolRes -> JSONObject().put("role", "tool").put("id", turn.callId).put("name", turn.name).put("result", turn.result).put("image", writeImage(turn.image))
    }

    private fun readTurn(json: JSONObject): Turn = when (json.getString("role")) {
        "user" -> Turn.User(json.getString("text"), readImage(json.optJSONObject("image")), readFile(json.optJSONObject("file")))
        "model" -> Turn.Model(json.getString("text"), json.getJSONArray("calls").decode {
            ToolCallReq(it.getString("id"), it.getString("name"), it.getJSONObject("args"), it.optJSONObject("raw"))
        })
        "tool" -> Turn.ToolRes(json.getString("id"), json.getString("name"), json.getString("result"), readImage(json.optJSONObject("image")))
        else -> error("Invalid chat turn")
    }

    private fun <T> JSONArray.decode(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }
}
