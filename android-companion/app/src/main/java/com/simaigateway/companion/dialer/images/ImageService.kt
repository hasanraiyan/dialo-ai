package com.simaigateway.companion.dialer.images

import android.content.Context
import com.simaigateway.companion.dialer.DialoCloud
import android.graphics.BitmapFactory
import java.util.Base64
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.AiProvider
import com.simaigateway.companion.dialer.AiStore
import com.simaigateway.companion.dialer.LibraryImages
import com.simaigateway.companion.dialer.ModelRole
import com.simaigateway.companion.dialer.ProviderKind
import com.simaigateway.companion.dialer.filesystem.FileEntry
import com.simaigateway.companion.dialer.filesystem.FileId
import com.simaigateway.companion.dialer.filesystem.FileRevision
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsException
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import com.simaigateway.companion.dialer.filesystem.VirtualFileSystem
import com.simaigateway.companion.dialer.importWithUniqueName
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

enum class ImageOperation {
    GENERATE,
    EDIT,
}

data class ImageJobRequest(
    val operation: ImageOperation,
    val prompt: String,
    val operationId: String = "",
    val aspectRatio: String? = null,
    val quality: String? = null,
    val sourcePath: String? = null,
    val sourceFileId: String? = null,
    val sourceRevision: String? = null,
    val threadId: String? = null,
)

/**
 * Idempotency ledger for image operations, so a replayed tool call never triggers a second paid request.
 *
 * - Writes are synchronous (`commit`): a crash right after a paid call cannot lose the "running" marker.
 * - Only non-sensitive fields are persisted. Prompts, file names (derived from prompts), source paths and
 *   provider/model are never written; the artifact is re-resolved from the Library by file id on replay.
 * - [claim] checks and registers an operation under one lock, so concurrent duplicates cannot both proceed.
 */
internal object ImageJobStore {
    private const val PREFS = "image_job_ledger"
    private val KEPT_KEYS = listOf("status", "operation_id", "file_id", "revision", "width", "height", "size_bytes", "aspect_ratio")
    private val BLOCKING = setOf("completed", "running", "uncertain")

    sealed interface Claim {
        data object Claimed : Claim
        data class Existing(val record: JSONObject) : Claim
        /** The ledger could not be written; the request must not be sent. */
        data object Unavailable : Claim
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun minimal(payload: JSONObject): JSONObject = JSONObject().also { out ->
        KEPT_KEYS.forEach { key -> if (payload.has(key)) out.put(key, payload.get(key)) }
    }

    @Synchronized
    fun get(ctx: Context, operationId: String): JSONObject? {
        if (operationId.isBlank()) return null
        val raw = prefs(ctx).getString(operationId, null) ?: return null
        val stored = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val trimmed = minimal(stored)
        // Entries written by older builds may hold prompts or file names: shrink them on first read.
        if (trimmed.length() != stored.length()) prefs(ctx).edit().putString(operationId, trimmed.toString()).commit()
        return trimmed
    }

    /** Durable write of the non-sensitive subset of [payload]. Returns false if it did not reach storage. */
    @Synchronized
    fun put(ctx: Context, operationId: String, payload: JSONObject): Boolean {
        if (operationId.isBlank()) return true
        return prefs(ctx).edit().putString(operationId, minimal(payload).toString()).commit()
    }

    @Synchronized
    fun claim(ctx: Context, operationId: String): Claim {
        val existing = get(ctx, operationId)
        if (existing != null && existing.optString("status") in BLOCKING) return Claim.Existing(existing)
        val running = JSONObject().put("status", "running").put("operation_id", operationId)
        return if (put(ctx, operationId, running)) Claim.Claimed else Claim.Unavailable
    }
}

/**
 * Provider-neutral image generation and editing service shared by Chat and Voice.
 * Enforces thread-scoped VFS authorization (never uses privileged UI actor for reads),
 * persistent operation-ID idempotency, bounded response streaming, and pre-commit revalidation.
 */
object ImageJobService {
    private const val MAX_JSON_RESPONSE_BYTES = 24 * 1024 * 1024

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    fun availabilityError(context: Context?, operation: ImageOperation): String? {
        val ctx = context ?: return null
        if (!AiPower.isEnabled(ctx)) return "Dialo AI is turned off."
        val role = if (operation == ImageOperation.GENERATE) ModelRole.IMAGE_GENERATION else ModelRole.IMAGE_EDITING
        val cloudMode = DialoCloud.enabled(ctx)
        val sel = (if (cloudMode) DialoCloud.selection(ctx, role) else AiStore.selection(role)) ?: return "No ${role.label.lowercase()} model selected in Settings → AI."
        if (cloudMode) return null
        val provider = AiStore.provider(sel.providerId) ?: return "Selected ${role.label.lowercase()} provider is unavailable."
        AiStore.apiKey(ctx, provider.id) ?: return "No API key saved for ${provider.name}."
        return null
    }

    suspend fun execute(
        context: Context,
        vfs: VirtualFileSystem,
        actor: VfsContext,
        request: ImageJobRequest,
        onCall: ((Call) -> Unit)? = null,
    ): JSONObject {
        val prompt = request.prompt.trim()
        if (prompt.isEmpty()) return errorJson("Prompt is required.")
        if (!AiPower.isEnabled(context)) return errorJson("Dialo AI is turned off.")

        val opId = request.operationId.trim()
        if (opId.isNotEmpty()) {
            val existing = ImageJobStore.get(context, opId)
            if (existing != null && existing.optString("status") in setOf("completed", "running", "uncertain")) {
                return replay(context, vfs, actor, opId, existing)
            }
        }

        val role = if (request.operation == ImageOperation.GENERATE) {
            ModelRole.IMAGE_GENERATION
        } else {
            ModelRole.IMAGE_EDITING
        }
        val cloudMode = !actor.isSimCall && DialoCloud.enabled(context)
        val sel = (if (cloudMode) DialoCloud.selection(context, role) else AiStore.selection(role))
            ?: return errorJson("No ${role.label.lowercase()} model is configured. Choose one in Settings → AI.")
        val provider = (if (cloudMode) DialoCloud.provider(sel) else AiStore.provider(sel.providerId))
            ?: return errorJson("The configured ${role.label.lowercase()} provider could not be found.")
        val apiKey = (if (cloudMode) {
            try {
                DialoCloud.session(context, sel).accessToken
            } catch (error: IOException) {
                return errorJson(error.message ?: "Dialo Cloud images are unavailable.")
            }
        } else AiStore.apiKey(context, provider.id))
            ?: return errorJson("No API key saved for ${provider.name}.")

        // Strictly use the caller's thread-scoped VfsContext (isUiActor = false) for source authorization.
        var sourceBytes: ByteArray? = null
        var resolvedSourceEntry: FileEntry? = null
        if (request.operation == ImageOperation.EDIT) {
            val sourceEntry = resolveAuthorizedSource(vfs, actor, request)
                ?: return errorJson("Provide an authorized Library image path or file_id from this conversation to edit.")
            resolvedSourceEntry = sourceEntry
            sourceBytes = try {
                vfs.readLibraryImage(actor, sourceEntry.fileId, sourceEntry.revision)
            } catch (e: VfsException) {
                return errorJson(e.message)
            }
        }

        // Check-and-register is one atomic step; if the marker cannot be stored, nothing is sent (no unrecorded charge).
        if (opId.isNotEmpty()) {
            when (val claim = ImageJobStore.claim(context, opId)) {
                is ImageJobStore.Claim.Existing -> return replay(context, vfs, actor, opId, claim.record)
                ImageJobStore.Claim.Unavailable -> return errorJson(
                    "Couldn't record this image request on the device, so it was not sent."
                )
                ImageJobStore.Claim.Claimed -> Unit
            }
        }

        /** Failure after the provider already returned an image: it may have been billed, so block auto-retry. */
        fun billedFailure(message: String, status: String = "uncertain"): JSONObject {
            val r = errorJson("$message The image may already have been billed, so it was not retried automatically.")
                .put("status", status)
            if (opId.isNotEmpty()) ImageJobStore.put(context, opId, JSONObject().put("status", "uncertain").put("operation_id", opId))
            return r
        }

        val requestedAspect = normalizeAspectRatio(request.aspectRatio)
        val adapterOutput = try {
            when (provider.kind) {
                ProviderKind.GEMINI -> GeminiImageAdapter.run(
                    http = http,
                    provider = provider,
                    model = sel.model,
                    apiKey = apiKey,
                    prompt = prompt,
                    aspectRatio = requestedAspect,
                    quality = request.quality,
                    sourceJpeg = sourceBytes,
                    onCall = onCall,
                )
                ProviderKind.OPENAI, ProviderKind.COMPATIBLE -> OpenAiImageAdapter.run(
                    http = if (cloudMode) DialoCloud.http.newBuilder().readTimeout(120, java.util.concurrent.TimeUnit.SECONDS).build() else http,
                    provider = provider,
                    model = sel.model,
                    apiKey = apiKey,
                    prompt = prompt,
                    aspectRatio = requestedAspect,
                    quality = request.quality,
                    sourceJpeg = sourceBytes,
                    idempotencyKey = opId.ifEmpty { null },
                    onCall = onCall,
                )
            }
        } catch (e: ImageProviderException) {
            val err = errorJson(e.message ?: "Image request failed.")
            if (opId.isNotEmpty()) ImageJobStore.put(context, opId, err)
            return err
        } catch (e: IOException) {
            val uncertain = errorJson(e.message ?: "Network interrupted during image request.")
                .put("status", "uncertain")
            if (opId.isNotEmpty()) ImageJobStore.put(context, opId, uncertain)
            return uncertain
        }

        // Revalidate AI power, cancellation, role/key, and source grant BEFORE writing to Library.
        try {
            actor.checkNotCancelled()
        } catch (e: VfsException) {
            return billedFailure(e.message, status = "cancelled")
        }
        val modelStillAuthorized = if (cloudMode) {
            DialoCloud.enabled(context) && DialoCloud.selection(context, role) == sel
        } else AiStore.selection(role) == sel && AiStore.apiKey(context, provider.id) != null
        if (!AiPower.isEnabled(context) || !modelStillAuthorized) {
            return billedFailure("AI power or image model authorization changed before saving.")
        }
        if (resolvedSourceEntry != null) {
            val stillAuthorized = resolveAuthorizedSource(vfs, actor, request) != null
            if (!stillAuthorized) {
                return billedFailure("Source image authorization was revoked before saving.")
            }
        }

        val (finalBytes, ext) = try {
            LibraryImages.normalizeGenerated(adapterOutput.bytes, actor)
        } catch (e: VfsException) {
            return billedFailure(e.message)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(finalBytes, 0, finalBytes.size, bounds)

        val baseName = buildBaseFilename(prompt, request.operation)
        val opLabel = if (request.operation == ImageOperation.EDIT) "Edited" else "Generated"
        // Library descriptions must be one line and at most VfsQuotas.MAX_DESCRIPTION_CHARS; prompts are often longer.
        val description = "$opLabel (${sel.model}): $prompt"
            .map { if (it.isISOControl() || it.isWhitespace()) ' ' else it }
            .joinToString("")
            .replace(Regex(" {2,}"), " ")
            .trim()
            .take(VfsQuotas.MAX_DESCRIPTION_CHARS)
            .trimEnd()
        // Internal Library write actor used strictly after all caller & post-response authorizations pass.
        val writeActor = internalActor(actor)
        val saved = try {
            importWithUniqueName(baseName, ext) { candidate ->
                vfs.importLibraryImage(writeActor, candidate, finalBytes, description)
            }
        } catch (e: VfsException) {
            return billedFailure(e.message)
        }

        val result = JSONObject()
            .put("status", "completed")
            .put("operation", request.operation.name.lowercase())
            .put("path", saved.path)
            .put("file_id", saved.fileId.value)
            .put("revision", saved.revision.value)
            .put("name", saved.path.substringAfterLast('/'))
            .put("width", bounds.outWidth.coerceAtLeast(1))
            .put("height", bounds.outHeight.coerceAtLeast(1))
            .put("size_bytes", saved.sizeBytes)
            .put("aspect_ratio", adapterOutput.actualAspectRatio)
            .put("provider", provider.name)
            .put("model", sel.model)
            .put("prompt", prompt.take(240))
            .put("presented_to_user", true)
            .put("note", "The image is already shown to the user in chat. Do not call present_file or any other file tool to show or open it; just reply briefly.")
            .apply {
                if (opId.isNotEmpty()) put("operation_id", opId)
                if (resolvedSourceEntry != null) put("source_path", resolvedSourceEntry.path)
            }
        if (opId.isNotEmpty()) ImageJobStore.put(context, opId, result)
        return result
    }

    /** Internal actor for Library writes and artifact re-checks, used only after caller authorization has passed. */
    private fun internalActor(actor: VfsContext) = VfsContext(
        threadId = actor.threadId,
        memoryEnabled = actor.memoryEnabled,
        aiEnabled = true,
        isUiActor = true,
        isCancelled = actor.isCancelled,
    )

    /**
     * Answers a repeated operation id without calling the provider. A completed operation is only replayed
     * while its image still exists in the Library; otherwise nothing is regenerated automatically.
     */
    private fun replay(context: Context, vfs: VirtualFileSystem, actor: VfsContext, opId: String, record: JSONObject): JSONObject {
        if (record.optString("status") != "completed") {
            return errorJson("This image request ($opId) may already be in progress or billed. Confirm before retrying.")
                .put("status", "uncertain")
        }
        val fileId = record.optString("file_id").takeIf { it.isNotBlank() }
        val entry = fileId?.let { runCatching { vfs.presentFile(internalActor(actor), fileId = FileId(it)) }.getOrNull() }
        if (entry == null || !entry.isLibraryImage) {
            return errorJson("The image saved for this request ($opId) is no longer in the Library. It was not regenerated; ask the user before creating another.")
                .put("status", "failed")
        }
        return JSONObject(record.toString())
            .put("path", entry.path)
            .put("name", entry.path.substringAfterLast('/'))
            .put("file_id", entry.fileId.value)
            .put("revision", entry.revision.value)
            .put("size_bytes", entry.sizeBytes)
            .put("replayed", true)
            .put("presented_to_user", true)
            .put("note", "The image is already shown to the user in chat. Do not call present_file or any other file tool to show or open it; just reply briefly.")
    }

    private fun resolveAuthorizedSource(
        vfs: VirtualFileSystem,
        actor: VfsContext,
        req: ImageJobRequest,
    ): FileEntry? {
        val fid = req.sourceFileId?.takeIf { it.isNotBlank() }?.let(::FileId)
        val path = req.sourcePath?.takeIf { it.isNotBlank() }
        if (fid == null && path == null) return null
        val entry = runCatching {
            vfs.presentFile(actor, path = path, fileId = fid)
        }.getOrNull() ?: return null
        if (!entry.isLibraryImage) return null
        val expectedRev = req.sourceRevision?.takeIf { it.isNotBlank() }?.let(::FileRevision)
        if (expectedRev != null && entry.revision != expectedRev) return null
        return entry
    }

    private fun normalizeAspectRatio(raw: String?): String = when (raw?.trim()) {
        "1:1", "16:9", "9:16", "4:3", "3:4", "3:2", "2:3" -> raw.trim()
        else -> "1:1"
    }

    private fun buildBaseFilename(prompt: String, op: ImageOperation): String {
        val prefix = if (op == ImageOperation.EDIT) "Edited" else "Generated"
        val slug = prompt
            .replace(Regex("[^A-Za-z0-9 ]+"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .take(4)
            .joinToString("-")
            .take(32)
        return if (slug.isNotBlank()) "$prefix-$slug" else prefix
    }

    private fun errorJson(message: String): JSONObject =
        JSONObject().put("status", "failed").put("error", message)

    internal fun readBoundedBytes(body: ResponseBody?, maxBytes: Int): ByteArray {
        val b = body ?: throw ImageProviderException("Empty response from provider.")
        val len = b.contentLength()
        if (len > maxBytes) throw ImageProviderException("Provider response exceeds size limit.")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        b.byteStream().use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) throw ImageProviderException("Provider response exceeds size limit.")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    internal fun readBoundedUtf8(body: ResponseBody?): String =
        readBoundedBytes(body, MAX_JSON_RESPONSE_BYTES).toString(Charsets.UTF_8)
}

internal data class AdapterOutput(val bytes: ByteArray, val actualAspectRatio: String)

internal class ImageProviderException(message: String) : Exception(message)

internal object OpenAiImageAdapter {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val JPEG_MEDIA = "image/jpeg".toMediaType()

    fun run(
        http: OkHttpClient,
        provider: AiProvider,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        quality: String?,
        sourceJpeg: ByteArray?,
        idempotencyKey: String?,
        onCall: ((Call) -> Unit)?,
    ): AdapterOutput {
        val base = provider.baseUrl.trimEnd('/')
        val (size, actualAspect) = when (aspectRatio) {
            "16:9", "4:3", "3:2" -> "1536x1024" to "3:2"
            "9:16", "3:4", "2:3" -> "1024x1536" to "2:3"
            else -> "1024x1024" to "1:1"
        }

        val builder = if (sourceJpeg == null) {
            val bodyJson = JSONObject()
                .put("model", model)
                .put("prompt", prompt)
                .put("n", 1)
                .put("size", size)
            if (!quality.isNullOrBlank()) bodyJson.put("quality", quality.trim())
            Request.Builder()
                .url("$base/images/generations")
                .header("Authorization", "Bearer $apiKey")
                .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
        } else {
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", model)
                .addFormDataPart("prompt", prompt)
                .addFormDataPart("size", size)
                .addFormDataPart(
                    "image",
                    "source.jpg",
                    sourceJpeg.toRequestBody(JPEG_MEDIA),
                )
            if (!quality.isNullOrBlank()) multipart.addFormDataPart("quality", quality.trim())
            Request.Builder()
                .url("$base/images/edits")
                .header("Authorization", "Bearer $apiKey")
                .post(multipart.build())
        }
        if (idempotencyKey != null) builder.header("Idempotency-Key", idempotencyKey)

        val call = http.newCall(builder.build())
        onCall?.invoke(call)
        call.execute().use { resp ->
            val raw = ImageJobService.readBoundedUtf8(resp.body)
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }
                    .getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Image request failed (HTTP ${resp.code})."
                throw ImageProviderException(msg)
            }
            val item = JSONObject(raw).optJSONArray("data")?.optJSONObject(0)
                ?: throw ImageProviderException("The provider returned no image data.")
            val b64 = item.optString("b64_json")
            if (b64.isNotBlank()) {
                return AdapterOutput(Base64.getMimeDecoder().decode(b64), actualAspect)
            }
            val url = item.optString("url")
            if (url.startsWith("https://")) {
                val dlReq = Request.Builder().url(url).get().build()
                val dlCall = http.newCall(dlReq)
                onCall?.invoke(dlCall)
                dlCall.execute().use { dl ->
                    if (!dl.isSuccessful) throw ImageProviderException("Could not download generated image (HTTP ${dl.code}).")
                    val bytes = ImageJobService.readBoundedBytes(dl.body, VfsQuotas.LIBRARY_MAX_FILE_BYTES.toInt())
                    return AdapterOutput(bytes, actualAspect)
                }
            }
            throw ImageProviderException("The provider returned an unsupported image response.")
        }
    }
}

internal object GeminiImageAdapter {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    fun run(
        http: OkHttpClient,
        provider: AiProvider,
        model: String,
        apiKey: String,
        prompt: String,
        aspectRatio: String,
        quality: String?,
        sourceJpeg: ByteArray?,
        onCall: ((Call) -> Unit)?,
    ): AdapterOutput {
        val base = provider.baseUrl.trimEnd('/')
        val parts = JSONArray()
        if (sourceJpeg != null) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", LibraryImages.JPEG_MIME)
                        .put("data", Base64.getEncoder().encodeToString(sourceJpeg))
                )
            )
        }
        parts.put(JSONObject().put("text", prompt))

        val imageConfig = JSONObject().put("aspectRatio", aspectRatio)
        when (quality?.trim()?.lowercase()) {
            "high" -> imageConfig.put("imageSize", "2K")
            "low", "medium" -> imageConfig.put("imageSize", "1K")
        }

        val genConfig = JSONObject()
            .put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            .put("imageConfig", imageConfig)

        val bodyJson = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", genConfig)

        val req = Request.Builder()
            .url("$base/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(bodyJson.toString().toRequestBody(JSON_MEDIA))
            .build()

        val call = http.newCall(req)
        onCall?.invoke(call)
        call.execute().use { resp ->
            val raw = ImageJobService.readBoundedUtf8(resp.body)
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(raw).optJSONObject("error")?.optString("message") }
                    .getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Gemini image request failed (HTTP ${resp.code})."
                throw ImageProviderException(msg)
            }
            val root = JSONObject(raw)
            val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
            val finishReason = candidate?.optString("finishReason").orEmpty()
            val respParts = candidate?.optJSONObject("content")?.optJSONArray("parts")
            if (respParts != null) {
                for (i in 0 until respParts.length()) {
                    val p = respParts.optJSONObject(i) ?: continue
                    val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data") ?: continue
                    val b64 = inline.optString("data")
                    if (b64.isNotBlank()) {
                        return AdapterOutput(Base64.getMimeDecoder().decode(b64), aspectRatio)
                    }
                }
            }
            if (finishReason == "SAFETY") {
                throw ImageProviderException("The image request was blocked by safety filters.")
            }
            if (respParts == null) {
                throw ImageProviderException("Gemini returned no image candidates.")
            }
            throw ImageProviderException("Gemini did not return an image.")
        }
    }
}
