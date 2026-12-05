package com.simaigateway.companion.dialer

import org.json.JSONObject
import java.util.TreeMap
import java.util.UUID

/** A provider decoder turns stream chunks into text and complete, ordered tool requests. */
internal sealed class ChatStreamDecoder(private val onDelta: (String) -> Unit) {
    private val text = StringBuilder()
    private var finished = false
    private var canExecuteTools = true
    private var hitOutputLimit = false

    protected fun append(delta: String?) {
        if (delta.isNullOrEmpty()) return
        text.append(delta)
        onDelta(delta)
    }

    protected fun finish(usable: Boolean, outputLimited: Boolean = false) {
        hitOutputLimit = hitOutputLimit || outputLimited
        finished = true
        canExecuteTools = canExecuteTools && usable
    }

    fun end() { finished = true }
    fun textOnly() = ModelOutput(text.toString(), emptyList())

    abstract fun accept(payload: JSONObject)
    protected abstract fun toolCalls(): List<ToolCallReq>

    fun result(): ModelOutput {
        if (hitOutputLimit) {
            throw ChatStreamException("The model reached its output limit before finishing.", text.toString())
        }
        if (!finished) {
            throw ChatStreamException("The provider stream ended before the reply was complete.", text.toString())
        }
        val calls = toolCalls()
        if (calls.isNotEmpty() && !canExecuteTools) {
            throw ChatStreamException("The provider did not finish its tool request. Retry the chat turn.")
        }
        if (calls.any { it.name.isBlank() } || calls.map { it.id }.toSet().size != calls.size) {
            throw ChatStreamException("The provider returned an invalid tool request. Retry the chat turn.")
        }
        return ModelOutput(text.toString(), calls)
    }
}

internal class GeminiChatStream(onDelta: (String) -> Unit) : ChatStreamDecoder(onDelta) {
    private val calls = mutableListOf<ToolCallReq>()

    override fun accept(payload: JSONObject) {
        val candidate = payload.optJSONArray("candidates")?.optJSONObject(0) ?: return
        val reason = candidate.opt("finishReason") as? String
        if (!reason.isNullOrBlank()) finish(reason == "STOP", outputLimited = reason == "MAX_TOKENS")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return
        for (index in 0 until parts.length()) {
            val part = parts.optJSONObject(index) ?: continue
            val call = part.optJSONObject("functionCall")
            when {
                call != null -> {
                    val arguments = call.opt("args")
                    if (arguments != null && arguments !is JSONObject) {
                        throw ChatStreamException("The provider returned invalid tool arguments.")
                    }
                    calls += ToolCallReq(
                        call.optString("id").ifBlank { UUID.randomUUID().toString() },
                        call.optString("name"),
                        arguments as? JSONObject ?: JSONObject(),
                        part
                    )
                }
                !part.optBoolean("thought") -> append(part.opt("text") as? String)
            }
        }
    }

    override fun toolCalls(): List<ToolCallReq> = calls.toList()
}

internal class OpenAiChatStream(onDelta: (String) -> Unit) : ChatStreamDecoder(onDelta) {
    private class PendingCall {
        var id: String? = null
        val name = StringBuilder()
        val args = StringBuilder()
    }

    private val pending = TreeMap<Int, PendingCall>()

    override fun accept(payload: JSONObject) {
        val choice = payload.optJSONArray("choices")?.optJSONObject(0) ?: return
        val reason = choice.opt("finish_reason") as? String
        if (!reason.isNullOrBlank()) {
            finish(reason in setOf("tool_calls", "stop", "function_call"), outputLimited = reason == "length")
        }
        val delta = choice.optJSONObject("delta") ?: return
        append(delta.opt("content") as? String)

        val calls = delta.optJSONArray("tool_calls") ?: return
        for (index in 0 until calls.length()) {
            val item = calls.optJSONObject(index) ?: continue
            val call = pending.getOrPut(item.optInt("index", index), ::PendingCall)
            val id = item.optString("id").takeIf { it.isNotBlank() }
            if (id != null) {
                if (call.id != null && call.id != id) throw ChatStreamException("The provider changed a tool call ID mid-stream.")
                call.id = id
            }
            val function = item.optJSONObject("function") ?: continue
            (function.opt("name") as? String)?.let(call.name::append)
            (function.opt("arguments") as? String)?.let(call.args::append)
        }
    }

    override fun toolCalls(): List<ToolCallReq> = pending.values.map { call ->
        val args = try {
            JSONObject(call.args.toString().ifBlank { "{}" })
        } catch (_: org.json.JSONException) {
            throw ChatStreamException("The provider returned invalid tool arguments.")
        }
        ToolCallReq(call.id ?: UUID.randomUUID().toString(), call.name.toString(), args)
    }
}

internal class ChatStreamException(message: String, val partialText: String = "") : Exception(message)
