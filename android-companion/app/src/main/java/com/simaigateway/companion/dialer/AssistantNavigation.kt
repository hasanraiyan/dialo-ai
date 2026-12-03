package com.simaigateway.companion.dialer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import org.json.JSONObject

internal sealed interface AssistantDestination {
    data object Home : AssistantDestination
    data object History : AssistantDestination
    data class Thread(val id: String) : AssistantDestination
    data class Call(val number: String, val name: String?, val timeMs: Long?, val type: Int?) : AssistantDestination
    data class AiCall(val id: String) : AssistantDestination
}

internal class AssistantBackStack(initial: List<AssistantDestination> = emptyList()) {
    private var entries by mutableStateOf(initial)
    val destination get() = entries.lastOrNull()
    val isOpen get() = destination != null

    fun openHome() {
        entries = listOf(AssistantDestination.Home)
    }

    fun openHistory() {
        entries = listOf(AssistantDestination.Home, AssistantDestination.History)
    }

    fun openThread(id: String) {
        entries = listOf(AssistantDestination.Home, AssistantDestination.History, AssistantDestination.Thread(id))
    }

    fun openCall(destination: AssistantDestination) {
        if (this.destination !is AssistantDestination.Home && this.destination !is AssistantDestination.Thread) return
        if (destination is AssistantDestination.Call || destination is AssistantDestination.AiCall) {
            entries = entries + destination
        }
    }

    fun back() {
        entries = entries.dropLast(1)
    }

    companion object {
        val Saver = listSaver<AssistantBackStack, String>(
            save = { stack ->
                stack.entries.map {
                    when (it) {
                        AssistantDestination.Home -> "home"
                        AssistantDestination.History -> "history"
                        is AssistantDestination.Thread -> "thread/${it.id}"
                        is AssistantDestination.Call -> "call/" + JSONObject()
                            .put("number", it.number).put("name", it.name).put("time", it.timeMs).put("type", it.type)
                        is AssistantDestination.AiCall -> "ai-call/${it.id}"
                    }
                }
            },
            restore = { values ->
                AssistantBackStack(values.mapNotNull { route ->
                    when {
                        route == "home" -> AssistantDestination.Home
                        route == "history" -> AssistantDestination.History
                        route.startsWith("thread/") && route.length > 7 ->
                            AssistantDestination.Thread(route.removePrefix("thread/"))
                        route.startsWith("call/") -> runCatching {
                            val call = JSONObject(route.removePrefix("call/"))
                            AssistantDestination.Call(
                                call.getString("number"), call.optString("name").takeIf { it.isNotBlank() },
                                call.optLong("time").takeIf { call.has("time") },
                                call.optInt("type").takeIf { call.has("type") }
                            )
                        }.getOrNull()
                        route.startsWith("ai-call/") && route.length > 8 ->
                            AssistantDestination.AiCall(route.removePrefix("ai-call/"))
                        else -> null
                    }
                })
            }
        )
    }
}
