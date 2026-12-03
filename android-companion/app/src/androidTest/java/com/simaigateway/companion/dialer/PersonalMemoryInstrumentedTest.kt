package com.simaigateway.companion.dialer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.simaigateway.companion.dialer.filesystem.AndroidAtomicStorage
import com.simaigateway.companion.dialer.filesystem.AutoLearnState
import com.simaigateway.companion.dialer.filesystem.EncryptedFileStore
import com.simaigateway.companion.dialer.filesystem.FileTools
import com.simaigateway.companion.dialer.filesystem.PersonalMemoryPolicy
import com.simaigateway.companion.dialer.filesystem.SecretStoreVfsCipher
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.tools.DefaultToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PersonalMemoryInstrumentedTest {

    private lateinit var appContext: Context
    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        for (dir in tempDirs) {
            runCatching { dir.deleteRecursively() }
        }
        tempDirs.clear()
    }

    private fun newIsolatedVfsRoot(prefix: String): File {
        val dir = File(appContext.noBackupFilesDir, "androidtest_${prefix}_${UUID.randomUUID()}").apply { mkdirs() }
        tempDirs.add(dir)
        return dir
    }

    private fun openRealDeviceVfs(root: File): VirtualFileSystem = VirtualFileSystem(
        EncryptedFileStore(
            rootDir = root,
            cipher = SecretStoreVfsCipher,
            storage = AndroidAtomicStorage,
        ),
    )

    @Test
    fun device_crossThreadRecallAndSettingsPersistenceAcrossRestart() = runBlocking {
        val root = newIsolatedVfsRoot("cross_thread")
        val vfs1 = openRealDeviceVfs(root)
        vfs1.setMemoryEnabled(true)
        assertTrue(vfs1.isAutoLearnEnabled())
        assertEquals(AutoLearnState.ENABLED, vfs1.getMemorySettings().autoLearnState)

        // Thread 1 learns a preference and a project note via gateway
        var auth1 = PersonalMemoryPolicy.authorizeTurn(
            settings = vfs1.getMemorySettings(),
            userText = "I prefer concise answers with code examples, and I am building Dialo.",
            turnKey = "chat:t1:r1",
            capturedForgetGeneration = vfs1.forgetGeneration(),
        )
        val reg1 = DefaultToolRegistry.create(
            context = appContext,
            vfs = vfs1,
            threadId = "t1",
            memoryAuthProvider = { auth1 },
        )
        val gw1 = ToolDiscoveryGateway(reg1, ToolRuntime.CHAT)

        val profileWrite = gw1.execute(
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
        assertEquals("ok", profileWrite.getString("status"))
        val profileRev1 = profileWrite.getJSONObject("result").getString("revision")

        val noteWrite = gw1.execute(
            JSONObject()
                .put("tool_id", "filesystem.write_file")
                .put(
                    "arguments",
                    JSONObject()
                        .put("path", "/user/memories/dialo.md")
                        .put("content", "- Building Dialo Android AI dialer.\n")
                        .put("description", "Active project")
                        .put("mode", "create")
                        .toString(),
                ),
        )
        assertEquals("ok", noteWrite.getString("status"))

        // Reopen real AndroidKeyStore + Tink encrypted VFS (simulating cold app restart)
        val vfs2 = openRealDeviceVfs(root)
        assertTrue(vfs2.isMemoryEnabled())
        assertTrue(vfs2.isAutoLearnEnabled())

        val thread2Ctx = VfsContext(
            threadId = "t2",
            memoryEnabled = vfs2.isMemoryEnabled(),
            memoryAuth = PersonalMemoryPolicy.authorizeTurn(vfs2.getMemorySettings(), "Help with Dialo."),
        )
        val prompt2 = FileTools.prompt(vfs2, thread2Ctx, hasWorkspace = true)
        assertTrue(prompt2.contains("Prefers concise answers with code examples."))
        assertTrue(prompt2.contains("Active project"))
        assertTrue(prompt2.contains("Automatic learning is ON"))

        // Correction in thread 2 updates profile.md in-place without duplication
        val auth2 = PersonalMemoryPolicy.authorizeTurn(
            settings = vfs2.getMemorySettings(),
            userText = "Actually, I prefer detailed explanations now.",
            turnKey = "chat:t2:r1",
            capturedForgetGeneration = vfs2.forgetGeneration(),
        )
        val reg2 = DefaultToolRegistry.create(
            context = appContext,
            vfs = vfs2,
            threadId = "t2",
            memoryAuthProvider = { auth2 },
        )
        val editRes = ToolDiscoveryGateway(reg2, ToolRuntime.CHAT).execute(
            JSONObject()
                .put("tool_id", "filesystem.edit_file")
                .put(
                    "arguments",
                    JSONObject()
                        .put("path", "/user/profile.md")
                        .put("expected_revision", profileRev1)
                        .put("old_text", "Prefers concise answers with code examples.")
                        .put("new_text", "Prefers detailed explanations.")
                        .toString(),
                ),
        )
        assertEquals("ok", editRes.getString("status"))
        assertEquals("- Prefers detailed explanations.", vfs2.readFile(thread2Ctx, "/user/profile.md").page.content)
    }

    @Test
    fun device_voiceLiveContinuityAndSuppressionEnforcement() {
        val root = newIsolatedVfsRoot("voice_live")
        val vfs = openRealDeviceVfs(root)
        vfs.setMemoryEnabled(true)

        val coordinator = VoiceMemoryCoordinator(
            threadId = "voice-1",
            vfs = vfs,
            sessionMemoryEnabled = true,
            initialForgetGeneration = vfs.forgetGeneration(),
            initialMemoryInvalidation = vfs.userInvalidation.value,
        )

        // Safe additive memory update in Voice keeps Live session alive and readable
        val addRes = coordinator.dispatchFileTool(
            name = "write_file",
            args = JSONObject()
                .put("path", "/user/memories/drinks.md")
                .put("content", "- Drinks oat latte.\n")
                .put("description", "Drink preference")
                .put("mode", "create"),
            operationId = "v-op-1",
            userText = "I drink oat lattes every morning.",
            isMicTurn = true,
            turnSequence = 1,
        )
        assertFalse(addRes.output.has("error"))
        assertTrue(addRes.savedAdditively)
        assertFalse(addRes.requiresSessionRestartAfterTurn)
        assertEquals(VoiceInvalidationAction.IGNORE, coordinator.onExternalOrLiveInvalidation(vfs.userInvalidation.value))

        // Subsequent read_file inside the same Live session sees fresh data
        val readRes = coordinator.dispatchFileTool(
            name = "read_file",
            args = JSONObject().put("path", "/user/memories/drinks.md"),
            operationId = "v-op-2",
            userText = "What drink do I like?",
            isMicTurn = false,
            turnSequence = 2,
        )
        assertTrue(readRes.output.getString("content").contains("oat latte"))
        val rev = readRes.output.getString("revision")

        // Explicit forget deletes and triggers post-turn invalidation + suppression
        val forgetRes = coordinator.dispatchFileTool(
            name = "delete_file",
            args = JSONObject().put("path", "/user/memories/drinks.md").put("expected_revision", rev),
            operationId = "v-op-3",
            userText = "Forget my drink preference.",
            isMicTurn = false,
            turnSequence = 3,
        )
        assertEquals("deleted", forgetRes.output.getString("status"))
        assertTrue(forgetRes.requiresSessionRestartAfterTurn)

        // Stale retry from pre-forget coordinator is fenced by forgetGeneration
        val staleSessionReplay = coordinator.dispatchFileTool(
            name = "write_file",
            args = JSONObject()
                .put("path", "/user/memories/drinks.md")
                .put("content", "- Drinks oat latte.\n")
                .put("mode", "create"),
            operationId = "v-op-1",
            userText = "What else?",
            isMicTurn = false,
            turnSequence = 4,
        )
        assertEquals("REVISION_CONFLICT", staleSessionReplay.output.getString("code"))

        // Fresh coordinator after restart/reconnect is still blocked from resurrecting forgotten fact by suppression
        val freshCoordinator = VoiceMemoryCoordinator(
            threadId = "voice-2",
            vfs = vfs,
            sessionMemoryEnabled = true,
            initialForgetGeneration = vfs.forgetGeneration(),
            initialMemoryInvalidation = vfs.userInvalidation.value,
        )
        val suppressedRes = freshCoordinator.dispatchFileTool(
            name = "write_file",
            args = JSONObject()
                .put("path", "/user/memories/drinks.md")
                .put("content", "- Drinks oat latte.\n")
                .put("mode", "create"),
            operationId = "v-op-1",
            userText = "What else?",
            isMicTurn = false,
            turnSequence = 1,
        )
        assertEquals("PERMISSION_DENIED", suppressedRes.output.getString("code"))
    }
}
