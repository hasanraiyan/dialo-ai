package com.simaigateway.companion.dialer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.simaigateway.companion.dialer.filesystem.AndroidAtomicStorage
import com.simaigateway.companion.dialer.filesystem.EncryptedFileStore
import com.simaigateway.companion.dialer.filesystem.SecretStoreVfsCipher
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.images.ImageJobRequest
import com.simaigateway.companion.dialer.images.ImageJobService
import com.simaigateway.companion.dialer.images.ImageJobStore
import com.simaigateway.companion.dialer.images.ImageOperation
import com.simaigateway.companion.dialer.tools.DefaultToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ImageServiceInstrumentedTest {

    private lateinit var appContext: Context
    private val tempDirs = mutableListOf<File>()
    private val createdProviderIds = mutableListOf<String>()
    private val createdJobIds = mutableListOf<String>()

    private var savedAiEnabled: Boolean = true
    private var savedVoice: AiSelection? = null
    private var savedChat: AiSelection? = null
    private var savedImageGen: AiSelection? = null
    private var savedImageEdit: AiSelection? = null

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        AiStore.init(appContext)
        savedAiEnabled = AiPower.isEnabled(appContext)
        savedVoice = AiStore.voice
        savedChat = AiStore.chat
        savedImageGen = AiStore.imageGeneration
        savedImageEdit = AiStore.imageEditing
        AiPower.setEnabled(appContext, true)
    }

    @After
    fun tearDown() {
        createdProviderIds.forEach { id -> runCatching { AiStore.remove(appContext, id) } }
        createdProviderIds.clear()

        if (createdJobIds.isNotEmpty()) {
            val prefs = appContext.getSharedPreferences("image_job_ledger", Context.MODE_PRIVATE)
            prefs.edit().apply { createdJobIds.forEach { remove(it) } }.commit()
            createdJobIds.clear()
        }

        AiStore.select(appContext, ModelRole.VOICE, savedVoice)
        AiStore.select(appContext, ModelRole.CHAT, savedChat)
        AiStore.select(appContext, ModelRole.IMAGE_GENERATION, savedImageGen)
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, savedImageEdit)
        AiPower.setEnabled(appContext, savedAiEnabled)

        tempDirs.forEach { dir -> runCatching { dir.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun newIsolatedVfs(prefix: String): VirtualFileSystem {
        val dir = File(appContext.noBackupFilesDir, "androidtest_img_${prefix}_${UUID.randomUUID()}").apply { mkdirs() }
        tempDirs.add(dir)
        return VirtualFileSystem(
            EncryptedFileStore(
                rootDir = dir,
                cipher = SecretStoreVfsCipher,
                storage = AndroidAtomicStorage,
            ),
        )
    }

    private fun testProvider(suffix: String, kind: ProviderKind, key: String): AiProvider {
        val id = "test_img_${suffix}_${UUID.randomUUID().toString().take(8)}"
        createdProviderIds.add(id)
        val p = AiProvider(id, "Test $suffix", kind, "https://127.0.0.1:1/invalid")
        AiStore.save(appContext, p, key)
        return p
    }

    private fun tinyJpeg(color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        return try {
            bmp.eraseColor(color)
            ByteArrayOutputStream().use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, out))
                out.toByteArray()
            }
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun aiStore_fourRolesPersistIndependently_andProviderRemovalClearsOnlyAffectedRoles() {
        val gem = testProvider("gem", ProviderKind.GEMINI, "test-gem-secret")
        val oai = testProvider("oai", ProviderKind.OPENAI, "test-oai-secret")
        AiStore.setModels(
            appContext,
            gem.id,
            listOf(
                AiModel("gemini-2.0-flash-live-001", voice = true, chat = false, imageGen = false, imageEdit = false),
                AiModel("gemini-2.5-flash-image", voice = false, chat = false, imageGen = true, imageEdit = true),
            ),
        )
        AiStore.setModels(
            appContext,
            oai.id,
            listOf(
                AiModel("gpt-4o", voice = false, chat = true, imageGen = false, imageEdit = false),
                AiModel("gpt-image-1", voice = false, chat = false, imageGen = true, imageEdit = true),
            ),
        )

        AiStore.select(appContext, ModelRole.VOICE, AiSelection(gem.id, "gemini-2.0-flash-live-001"))
        AiStore.select(appContext, ModelRole.CHAT, AiSelection(oai.id, "gpt-4o"))
        AiStore.select(appContext, ModelRole.IMAGE_GENERATION, AiSelection(oai.id, "gpt-image-1"))
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, AiSelection(gem.id, "gemini-2.5-flash-image"))

        assertEquals(gem.id, AiStore.selection(ModelRole.VOICE)?.providerId)
        assertEquals(oai.id, AiStore.selection(ModelRole.CHAT)?.providerId)
        assertEquals(oai.id, AiStore.selection(ModelRole.IMAGE_GENERATION)?.providerId)
        assertEquals(gem.id, AiStore.selection(ModelRole.IMAGE_EDITING)?.providerId)

        // Disabling Image Editing clears only that role.
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, null)
        assertNull(AiStore.selection(ModelRole.IMAGE_EDITING))
        assertEquals("gpt-image-1", AiStore.selection(ModelRole.IMAGE_GENERATION)?.model)

        // Re-select Image Editing with Gemini and remove OpenAI provider.
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, AiSelection(gem.id, "gemini-2.5-flash-image"))
        AiStore.remove(appContext, oai.id)

        assertNull(AiStore.provider(oai.id))
        assertNull(AiStore.apiKey(appContext, oai.id))
        assertNull(AiStore.selection(ModelRole.CHAT))
        assertNull(AiStore.selection(ModelRole.IMAGE_GENERATION))
        assertEquals(gem.id, AiStore.selection(ModelRole.VOICE)?.providerId)
        assertEquals(gem.id, AiStore.selection(ModelRole.IMAGE_EDITING)?.providerId)
    }

    @Test
    fun imageJobService_enforcesPowerRolesAclAndIdempotentLedgerOnDeviceVfs() = runBlocking {
        val vfs = newIsolatedVfs("acl")
        val uiActor = VfsContext(isUiActor = true)

        val imgA = vfs.importLibraryImage(uiActor, "cat.jpg", tinyJpeg(Color.RED))
        val imgOther = vfs.importLibraryImage(uiActor, "secret.jpg", tinyJpeg(Color.BLUE))
        val note = vfs.writeFile(VfsContext(threadId = "t1", aiEnabled = true), "/workspace/todo.txt", "hello")

        val oai = testProvider("oai_exec", ProviderKind.OPENAI, "sk-never-logged-secret")
        AiStore.select(appContext, ModelRole.IMAGE_GENERATION, null)
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, null)

        val thread1Actor = VfsContext(
            threadId = "t1",
            aiEnabled = true,
            libraryFileIds = setOf(imgA.fileId),
        )

        // 1. AiPower off blocks execution
        AiPower.setEnabled(appContext, false)
        val offRes = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor.copy(aiEnabled = false),
            request = ImageJobRequest(ImageOperation.GENERATE, "A lighthouse", "t1:op-off"),
        )
        assertEquals("failed", offRes.optString("status"))
        assertEquals("Dialo AI is turned off.", offRes.optString("error"))

        AiPower.setEnabled(appContext, true)

        // 2. Missing prompt rejected
        val blankPromptRes = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor,
            request = ImageJobRequest(ImageOperation.GENERATE, "   ", "t1:op-blank"),
        )
        assertEquals("failed", blankPromptRes.optString("status"))
        assertEquals("Prompt is required.", blankPromptRes.optString("error"))

        // 3. Unconfigured Image Generation role rejected with Settings guidance
        val noModelRes = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor,
            request = ImageJobRequest(ImageOperation.GENERATE, "A lighthouse", "t1:op-nomodel"),
        )
        assertEquals("failed", noModelRes.optString("status"))
        assertTrue(noModelRes.optString("error").contains("Settings"))

        // Configure IMAGE_EDITING for edit ACL checks
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, AiSelection(oai.id, "gpt-image-1"))

        // 4. Editing another thread's / unshared Library image is denied
        val crossThreadEdit = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor,
            request = ImageJobRequest(
                operation = ImageOperation.EDIT,
                prompt = "Turn blue",
                operationId = "t1:op-cross",
                sourceFileId = imgOther.fileId.value,
            ),
        )
        assertEquals("failed", crossThreadEdit.optString("status"))
        assertTrue(crossThreadEdit.optString("error").contains("authorized Library image"))

        // 5. Editing from a SIM call actor (even if libraryFileIds were populated) is denied by VfsContext
        val simEdit = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = VfsContext(threadId = "sim:1", aiEnabled = true, isSimCall = true, libraryFileIds = setOf(imgA.fileId)),
            request = ImageJobRequest(
                operation = ImageOperation.EDIT,
                prompt = "SIM attempt",
                operationId = "sim:op-1",
                sourceFileId = imgA.fileId.value,
            ),
        )
        assertEquals("failed", simEdit.optString("status"))
        assertTrue(simEdit.optString("error").contains("authorized Library image"))

        // 6. Editing a non-image VFS note is rejected even when present in thread1
        val nonImageEdit = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor,
            request = ImageJobRequest(
                operation = ImageOperation.EDIT,
                prompt = "Edit text",
                operationId = "t1:op-nonimg",
                sourcePath = note.path,
            ),
        )
        assertEquals("failed", nonImageEdit.optString("status"))
        assertTrue(nonImageEdit.optString("error").contains("authorized Library image"))

        // 7. Idempotent ledger strips sensitive fields and replays completed entry without network call
        val completedOpId = "test_op_done_${UUID.randomUUID()}"
        val pendingOpId = "test_op_pending_${UUID.randomUUID()}"
        createdJobIds.add(completedOpId)
        createdJobIds.add(pendingOpId)

        ImageJobStore.put(
            appContext,
            completedOpId,
            JSONObject()
                .put("status", "completed")
                .put("file_id", imgA.fileId.value)
                .put("path", imgA.path)
                .put("prompt", "sk-never-logged-secret")
                .put("provider", oai.name)
                .put("model", "gpt-image-1"),
        )
        val rawStored = appContext.getSharedPreferences("image_job_ledger", Context.MODE_PRIVATE)
            .getString(completedOpId, "").orEmpty()
        assertFalse(rawStored.contains("sk-never-logged-secret"))
        assertFalse(rawStored.contains("prompt"))

        val replayRes = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor,
            request = ImageJobRequest(ImageOperation.GENERATE, "A lighthouse", completedOpId),
        )
        assertEquals("completed", replayRes.optString("status"))
        assertTrue(replayRes.optBoolean("replayed"))
        assertEquals(imgA.fileId.value, replayRes.optString("file_id"))

        // 8. Uncertain/in-flight ledger record blocks duplicate auto-retry with status="uncertain"
        ImageJobStore.put(appContext, pendingOpId, JSONObject().put("status", "uncertain"))
        val uncertainRes = ImageJobService.execute(
            context = appContext,
            vfs = vfs,
            actor = thread1Actor,
            request = ImageJobRequest(ImageOperation.GENERATE, "A lighthouse", pendingOpId),
        )
        assertEquals("uncertain", uncertainRes.optString("status"))
        assertTrue(uncertainRes.optString("error").contains("already be in progress"))
    }

    @Test
    fun toolDiscoveryGateway_exposesImageToolsInChatAndVoiceAndChecksAvailability() {
        val vfs = newIsolatedVfs("tools")
        val oai = testProvider("oai_tools", ProviderKind.OPENAI, "sk-tools")
        AiStore.select(appContext, ModelRole.IMAGE_GENERATION, AiSelection(oai.id, "dall-e-3"))
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, null)

        val reg = DefaultToolRegistry.create(
            context = appContext,
            vfs = vfs,
            threadId = "t-tools",
        )
        assertNotNull(reg.findByName("generate_image"))
        assertNotNull(reg.findByName("edit_image"))

        val chatGw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)
        val voiceGw = ToolDiscoveryGateway(reg, ToolRuntime.VOICE)

        val genChatResolved = chatGw.resolveExecute(
            JSONObject().put("tool_id", "image.generate_image").put("arguments", JSONObject().put("prompt", "A mountain")),
            isCancelled = { false },
        )
        val genVoiceResolved = voiceGw.resolveExecute(
            JSONObject().put("tool_id", "image.generate_image").put("arguments", JSONObject().put("prompt", "A mountain")),
            isCancelled = { false },
        )
        assertTrue(genChatResolved is ToolDiscoveryGateway.Resolution.Ready)
        assertTrue(genVoiceResolved is ToolDiscoveryGateway.Resolution.Ready)

        // IMAGE_EDITING not selected yet -> edit_image rejected by gateway availability check
        val editRejected = chatGw.resolveExecute(
            JSONObject().put("tool_id", "image.edit_image").put("arguments", JSONObject().put("prompt", "Edit")),
            isCancelled = { false },
        )
        assertTrue(editRejected is ToolDiscoveryGateway.Resolution.Rejected)

        // Configure IMAGE_EDITING -> now edit_image is Ready for both Chat and Voice
        AiStore.select(appContext, ModelRole.IMAGE_EDITING, AiSelection(oai.id, "gpt-image-1"))
        val editReady = voiceGw.resolveExecute(
            JSONObject().put("tool_id", "image.edit_image").put("arguments", JSONObject().put("prompt", "Edit")),
            isCancelled = { false },
        )
        assertTrue(editReady is ToolDiscoveryGateway.Resolution.Ready)
    }
}
