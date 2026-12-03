package com.simaigateway.companion.dialer

import com.simaigateway.companion.dialer.filesystem.AesGcmVfsCipher
import com.simaigateway.companion.dialer.filesystem.EncryptedFileStore
import com.simaigateway.companion.dialer.filesystem.FileTools
import com.simaigateway.companion.dialer.filesystem.JavaAtomicStorage
import com.simaigateway.companion.dialer.filesystem.MemoryTurnAuthorization
import com.simaigateway.companion.dialer.filesystem.PersonalMemoryPolicy
import com.simaigateway.companion.dialer.filesystem.TinkStreamingVfsCipher
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.tools.DefaultToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChatAndVoiceMemoryIntegrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `chat gateway and cross-thread restart recall persist and update memory without duplicates`() = runBlocking {
        val root = tmp.newFolder("chat_vfs")
        val cipher = AesGcmVfsCipher()
        val streaming = TinkStreamingVfsCipher.inMemory()
        fun openVfs() = VirtualFileSystem(
            EncryptedFileStore(root, cipher = cipher, storage = JavaAtomicStorage, streamingCipher = streaming),
        )

        val vfs1 = openVfs()
        vfs1.setMemoryEnabled(true)

        var currentTurnAuth = PersonalMemoryPolicy.authorizeTurn(
            settings = vfs1.getMemorySettings(),
            userText = "I prefer concise answers with code examples.",
            turnKey = "chat:thread-1:run-1",
            capturedForgetGeneration = vfs1.forgetGeneration(),
        )
        val registry = DefaultToolRegistry.create(
            vfs = vfs1,
            threadId = "thread-1",
            memoryAuthProvider = { currentTurnAuth },
        )
        val gateway = ToolDiscoveryGateway(registry, ToolRuntime.CHAT)

        // Thread 1 learns preference automatically via gateway execute_tool
        val writeRes = gateway.execute(
            JSONObject()
                .put("tool_id", "filesystem.write_file")
                .put(
                    "arguments",
                    JSONObject()
                        .put("path", "/user/profile.md")
                        .put("content", "- Prefers concise answers with code examples.")
                        .toString(),
                ),
        )
        assertEquals("ok", writeRes.getString("status"))
        val rev1 = writeRes.getJSONObject("result").getString("revision")

        // Simulate app restart & new Chat thread (thread-2)
        val vfs2 = openVfs()
        val thread2Ctx = VfsContext(
            threadId = "thread-2",
            memoryEnabled = vfs2.isMemoryEnabled(),
            memoryAuth = PersonalMemoryPolicy.authorizeTurn(vfs2.getMemorySettings(), "Help me write a parser."),
        )
        val promptInThread2 = FileTools.prompt(vfs2, thread2Ctx, hasWorkspace = true)
        assertTrue(promptInThread2.contains("Prefers concise answers with code examples."))

        // Correction in thread-2 updates existing preference in-place without duplication
        var thread2Auth = PersonalMemoryPolicy.authorizeTurn(
            settings = vfs2.getMemorySettings(),
            userText = "Actually, I prefer detailed explanations now.",
            turnKey = "chat:thread-2:run-1",
            capturedForgetGeneration = vfs2.forgetGeneration(),
        )
        val reg2 = DefaultToolRegistry.create(
            vfs = vfs2,
            threadId = "thread-2",
            memoryAuthProvider = { thread2Auth },
        )
        val gw2 = ToolDiscoveryGateway(reg2, ToolRuntime.CHAT)
        val editRes = gw2.execute(
            JSONObject()
                .put("tool_id", "filesystem.edit_file")
                .put(
                    "arguments",
                    JSONObject()
                        .put("path", "/user/profile.md")
                        .put("expected_revision", rev1)
                        .put("old_text", "Prefers concise answers with code examples.")
                        .put("new_text", "Prefers detailed explanations.")
                        .toString(),
                ),
        )
        assertEquals("ok", editRes.getString("status"))
        val updatedContent = vfs2.readFile(thread2Ctx, "/user/profile.md").page.content
        assertEquals("- Prefers detailed explanations.", updatedContent)
        assertFalse(updatedContent.contains("concise answers"))

        // Unauthenticated gateway registry (default no user text) must deny /user/ mutations
        val unauthReg = DefaultToolRegistry.create(vfs = vfs2, threadId = "thread-3")
        val unauthGw = ToolDiscoveryGateway(unauthReg, ToolRuntime.CHAT)
        val denied = unauthGw.execute(
            JSONObject()
                .put("tool_id", "filesystem.delete_file")
                .put("arguments", JSONObject().put("path", "/user/profile.md").toString()),
        )
        assertEquals("error", denied.getString("status"))
        assertEquals("PERMISSION_DENIED", denied.getJSONObject("error").getString("code"))
    }

    @Test
    fun `voice coordinator keeps Live session alive for safe additive saves and restarts on corrections, revocations, and external changes`() {
        val store = EncryptedFileStore(tmp.newFolder("voice_vfs"), cipher = AesGcmVfsCipher(), storage = JavaAtomicStorage)
        val vfs = VirtualFileSystem(store)
        vfs.setMemoryEnabled(true)

        val coordinator = VoiceMemoryCoordinator(
            threadId = "voice-thread-1",
            vfs = vfs,
            sessionMemoryEnabled = true,
            initialForgetGeneration = vfs.forgetGeneration(),
            initialMemoryInvalidation = vfs.userInvalidation.value,
        )

        // 1. Safe additive write in Voice -> succeeds AND does NOT require Live session restart
        val addNote = coordinator.dispatchFileTool(
            name = "write_file",
            args = JSONObject()
                .put("path", "/user/memories/work.md")
                .put("content", "- Role: Staff Android Engineer.\n")
                .put("description", "Work context")
                .put("mode", "create"),
            operationId = "voice-op-1",
            userText = "I work as a Staff Android Engineer.",
            isMicTurn = false,
            turnSequence = 1,
        )
        assertFalse(addNote.output.has("error"))
        assertTrue(addNote.savedAdditively)
        assertFalse(addNote.requiresSessionRestartAfterTurn)
        assertEquals(VoiceInvalidationAction.IGNORE, coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value))

        // 2. Subsequent read_file in the same Voice session sees fresh persisted data
        val readBack = coordinator.dispatchFileTool(
            name = "read_file",
            args = JSONObject().put("path", "/user/memories/work.md"),
            operationId = "voice-op-2",
            userText = "What do you know about my work?",
            isMicTurn = false,
            turnSequence = 2,
        )
        assertTrue(readBack.output.getString("content").contains("Staff Android Engineer"))
        val rev1 = readBack.output.getString("revision")

        // 3. Purely additive edit_file (preserving old_text) also keeps Live session alive
        val additiveEdit = coordinator.dispatchFileTool(
            name = "edit_file",
            args = JSONObject()
                .put("path", "/user/memories/work.md")
                .put("expected_revision", rev1)
                .put("old_text", "- Role: Staff Android Engineer.\n")
                .put("new_text", "- Role: Staff Android Engineer.\n- Focus: On-device voice AI."),
            operationId = "voice-op-3",
            userText = "I focus on on-device voice AI.",
            isMicTurn = true,
            turnSequence = 3,
        )
        assertFalse(additiveEdit.output.has("error"))
        assertTrue(additiveEdit.savedAdditively)
        assertFalse(additiveEdit.requiresSessionRestartAfterTurn)
        assertEquals(VoiceInvalidationAction.IGNORE, coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value))
        val rev2 = additiveEdit.output.getString("revision")

        // 4. Turning off auto-learn mid-session takes effect immediately without killing Voice
        vfs.setAutoLearnEnabled(false)
        val blockedAuto = coordinator.dispatchFileTool(
            name = "write_file",
            args = JSONObject()
                .put("path", "/user/memories/tea.md")
                .put("content", "Likes matcha")
                .put("mode", "create"),
            operationId = "voice-op-4",
            userText = "I drink matcha sometimes.",
            isMicTurn = false,
            turnSequence = 4,
        )
        assertEquals("PERMISSION_DENIED", blockedAuto.output.getString("code"))

        // Explicit remember still works in Voice while auto-learn is OFF
        val explicitInVoice = coordinator.dispatchFileTool(
            name = "write_file",
            args = JSONObject()
                .put("path", "/user/memories/tea.md")
                .put("content", "Likes matcha")
                .put("mode", "create"),
            operationId = "voice-op-5",
            userText = "Remember that I like matcha.",
            isMicTurn = false,
            turnSequence = 5,
        )
        assertFalse(explicitInVoice.output.has("error"))
        assertTrue(explicitInVoice.savedAdditively)
        assertFalse(explicitInVoice.requiresSessionRestartAfterTurn)
        assertEquals(VoiceInvalidationAction.IGNORE, coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value))

        // 5. Correction (changing existing text) requires safe post-turn invalidation
        val correction = coordinator.dispatchFileTool(
            name = "edit_file",
            args = JSONObject()
                .put("path", "/user/memories/work.md")
                .put("expected_revision", rev2)
                .put("old_text", "Staff Android Engineer")
                .put("new_text", "Principal Android Engineer"),
            operationId = "voice-op-6",
            userText = "Actually, I was promoted to Principal Android Engineer.",
            isMicTurn = false,
            turnSequence = 6,
        )
        assertFalse(correction.output.has("error"))
        assertFalse(correction.savedAdditively)
        assertTrue(correction.requiresSessionRestartAfterTurn)
        // Own destructive change does not trigger immediate external stop mid-playback
        assertEquals(VoiceInvalidationAction.IGNORE, coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value))

        // 6. External UI edit triggers STOP_MEMORY_CHANGED; disabling memory triggers STOP_MEMORY_DISABLED
        vfs.writeFile(VfsContext(memoryEnabled = true, isUiActor = true), "/user/profile.md", "Edited in UI")
        assertEquals(
            VoiceInvalidationAction.STOP_MEMORY_CHANGED,
            coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value),
        )

        vfs.setMemoryEnabled(false)
        assertEquals(
            VoiceInvalidationAction.STOP_MEMORY_DISABLED,
            coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value),
        )
        val afterDisable = coordinator.dispatchFileTool(
            name = "read_file",
            args = JSONObject().put("path", "/user/profile.md"),
            operationId = "voice-op-7",
            userText = "Read my profile",
            isMicTurn = false,
            turnSequence = 7,
        )
        assertTrue(afterDisable.memoryWasDisabled)
        assertEquals("PERMISSION_DENIED", afterDisable.output.getString("code"))
    }
}
