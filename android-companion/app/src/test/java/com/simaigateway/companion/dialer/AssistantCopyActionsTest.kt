package com.simaigateway.companion.dialer

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantCopyActionsTest {
    @Test
    fun `tool rounds only expose Copy for the final reply after completion`() {
        val run = ChatRun("run", "attempt", ChatRunStatus.RUNNING, AiSelection("provider", "model"))
        val thread = ChatThread(
            id = "thread",
            run = run,
            messages = listOf(
                ChatMsg(role = "user", text = "Check my calendar", runId = run.id),
                ChatMsg(id = "progress", role = "assistant", text = "Checking.", runId = run.id),
                ChatMsg(role = "tool", tool = ToolStep("tool", "list_events", "{}"), runId = run.id),
                ChatMsg(id = "final", role = "assistant", text = "Calendar checked.", runId = run.id),
            ),
        )

        assertEquals(emptySet<String>(), thread.copyableReplyIds())
        assertEquals(emptySet<String>(), thread.copy(run = run.copy(status = ChatRunStatus.WAITING)).copyableReplyIds())
        assertEquals(setOf("final"), thread.copy(run = run.copy(status = ChatRunStatus.COMPLETED)).copyableReplyIds())
        assertEquals(
            setOf("final"),
            thread.copy(run = null, previousRuns = listOf(run.copy(status = ChatRunStatus.COMPLETED))).copyableReplyIds(),
        )
    }

    @Test
    fun `older replies without run ids have one Copy action per prompt`() {
        val thread = ChatThread(
            id = "legacy",
            messages = listOf(
                ChatMsg(role = "user", text = "First question"),
                ChatMsg(id = "first", role = "assistant", text = "First answer"),
                ChatMsg(role = "user", text = "Second question"),
                ChatMsg(id = "progress", role = "assistant", text = "Checking."),
                ChatMsg(id = "second", role = "assistant", text = "Second answer"),
            ),
        )

        assertEquals(setOf("first", "second"), thread.copyableReplyIds())
    }
}
