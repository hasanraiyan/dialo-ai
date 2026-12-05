package com.simaigateway.companion.dialer

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ProviderKind(
    val label: String,
    val defaultBase: String,
    val blurb: String,
    val apiKeyUrl: String? = null,
) {
    SIE("Superlinked SIE", "https://api.superlinked.com/v1", "Chat with your Superlinked key", "https://console.superlinked.com/"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com", "Gemini Live & chat", "https://aistudio.google.com/app/apikey"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "Realtime & GPT chat", "https://platform.openai.com/api-keys"),
    COMPATIBLE("OpenAI-compatible", "", "Custom HTTPS endpoint")
}

enum class ModelRole(val label: String) {
    VOICE("Voice calls"),
    CHAT("Chat assistant"),
    IMAGE_GENERATION("Image generation"),
    IMAGE_EDITING("Image editing"),
    SPEECH_TO_TEXT("Speech-to-text"),
    EMBEDDING("Embedding model"),
}

data class AiProvider(val id: String, val name: String, val kind: ProviderKind, val baseUrl: String)

/** A model a provider offers. [voice] = realtime/live audio, [chat] = text chat, [imageGen]/[imageEdit] = image output, [stt] = speech-to-text. */
data class AiModel(
    val id: String,
    val voice: Boolean,
    val chat: Boolean,
    val imageGen: Boolean = false,
    val imageEdit: Boolean = false,
    val stt: Boolean = false,
    val embedding: Boolean = false,
)

data class AiSelection(val providerId: String, val model: String)

/** Encrypts small secrets (API keys) with a key that never leaves the Android Keystore. */
object SecretStore {
    private const val ALIAS = "dialo_ai_secrets"
    private const val FILE = "ai_secrets"

    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build()
        )
        return gen.generateKey()
    }

    /** Encrypts any text to a storable string (used for call records). */
    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    /** Reverses [seal]; null if it can't be read. */
    fun open(sealed: String): String? = try {
        val parts = sealed.split(":")
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        }
        String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)))
    } catch (_: Throwable) { null }

    fun put(ctx: Context, name: String, secret: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val ct = c.doFinal(secret.toByteArray())
        val v = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(name, v).apply()
    }

    fun get(ctx: Context, name: String): String? {
        val v = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(name, null) ?: return null
        return try {
            val (iv, ct) = v.split(":").let { Base64.decode(it[0], Base64.NO_WRAP) to Base64.decode(it[1], Base64.NO_WRAP) }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
            String(c.doFinal(ct))
        } catch (_: Throwable) { null }
    }

    fun remove(ctx: Context, name: String) {
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().remove(name).apply()
    }
}

/**
 * AI accounts defined once (provider + key), then models chosen for voice, chat, image generation, and image editing.
 * Keys are encrypted with the Keystore and never written to logs or the provider list.
 */
object AiStore {
    private const val FILE = "ai_prefs"

    var providers by mutableStateOf<List<AiProvider>>(emptyList()); private set
    var voice by mutableStateOf<AiSelection?>(null); private set
    var chat by mutableStateOf<AiSelection?>(null); private set
    var imageGeneration by mutableStateOf<AiSelection?>(null); private set
    var imageEditing by mutableStateOf<AiSelection?>(null); private set
    var speechToText by mutableStateOf<AiSelection?>(null); private set
    var embedding by mutableStateOf<AiSelection?>(null); private set
    private val modelCache = mutableStateMapOf<String, List<AiModel>>()

    @Volatile private var loaded = false
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        AiPower.init(ctx)
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val p = prefs(ctx)
            providers = try {
                val arr = JSONArray(p.getString("providers", "[]"))
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.getJSONObject(i)
                    val kind = ProviderKind.values().firstOrNull { it.name == o.optString("kind") } ?: return@mapNotNull null
                    AiProvider(o.getString("id"), o.optString("name"), kind, o.optString("baseUrl"))
                }
            } catch (_: Throwable) { emptyList() }
            voice = parseSel(p.getString("voice", null))
            chat = parseSel(p.getString("chat", null))
            imageGeneration = parseSel(p.getString("image_generation", null))
            imageEditing = parseSel(p.getString("image_editing", null))
            speechToText = parseSel(p.getString("speech_to_text", null))
            embedding = parseSel(p.getString("embedding", null))
            providers.forEach { prov ->
                p.getString("models_${prov.id}", null)?.let { modelCache[prov.id] = parseModels(it) }
            }
            loaded = true
        }
    }

    fun models(providerId: String): List<AiModel> = modelCache[providerId].orEmpty()
    fun provider(id: String?): AiProvider? = providers.firstOrNull { it.id == id }
    fun apiKey(ctx: Context, id: String): String? = SecretStore.get(ctx, "key_$id")
    fun hasKey(ctx: Context, id: String): Boolean = apiKey(ctx, id) != null

    /** Adds or replaces a provider. A null/blank [key] keeps the key already stored. */
    fun save(ctx: Context, p: AiProvider, key: String?) {
        init(ctx)
        if (!key.isNullOrBlank()) SecretStore.put(ctx, "key_${p.id}", key.trim())
        providers = if (providers.any { it.id == p.id }) providers.map { if (it.id == p.id) p else it } else providers + p
        persistProviders(ctx)
    }

    fun remove(ctx: Context, id: String) {
        init(ctx)
        providers = providers.filterNot { it.id == id }
        modelCache.remove(id)
        SecretStore.remove(ctx, "key_$id")
        prefs(ctx).edit().remove("models_$id").apply()
        if (voice?.providerId == id) select(ctx, ModelRole.VOICE, null)
        if (chat?.providerId == id) select(ctx, ModelRole.CHAT, null)
        if (imageGeneration?.providerId == id) select(ctx, ModelRole.IMAGE_GENERATION, null)
        if (imageEditing?.providerId == id) select(ctx, ModelRole.IMAGE_EDITING, null)
        if (speechToText?.providerId == id) select(ctx, ModelRole.SPEECH_TO_TEXT, null)
        if (embedding?.providerId == id) select(ctx, ModelRole.EMBEDDING, null)
        persistProviders(ctx)
    }

    fun setModels(ctx: Context, id: String, list: List<AiModel>) {
        modelCache[id] = list
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("v", it.voice)
                    .put("c", it.chat)
                    .put("ig", it.imageGen)
                    .put("ie", it.imageEdit)
                    .put("stt", it.stt)
                    .put("emb", it.embedding)
            )
        }
        prefs(ctx).edit().putString("models_$id", arr.toString()).apply()
    }

    fun select(ctx: Context, role: ModelRole, sel: AiSelection?) {
        init(ctx)
        val v = sel?.let { it.providerId + "|" + it.model }
        when (role) {
            ModelRole.VOICE -> voice = sel
            ModelRole.CHAT -> chat = sel
            ModelRole.IMAGE_GENERATION -> imageGeneration = sel
            ModelRole.IMAGE_EDITING -> imageEditing = sel
            ModelRole.SPEECH_TO_TEXT -> speechToText = sel
            ModelRole.EMBEDDING -> embedding = sel
        }
        prefs(ctx).edit().apply { if (v == null) remove(role.name.lowercase()) else putString(role.name.lowercase(), v) }.apply()
    }

    fun selection(role: ModelRole) = when (role) {
        ModelRole.VOICE -> voice
        ModelRole.CHAT -> chat
        ModelRole.IMAGE_GENERATION -> imageGeneration
        ModelRole.IMAGE_EDITING -> imageEditing
        ModelRole.SPEECH_TO_TEXT -> speechToText
        ModelRole.EMBEDDING -> embedding
    }

    private fun persistProviders(ctx: Context) {
        val arr = JSONArray()
        providers.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind.name).put("baseUrl", it.baseUrl))
        }
        prefs(ctx).edit().putString("providers", arr.toString()).apply()
    }

    private fun parseSel(raw: String?): AiSelection? {
        val parts = raw?.split("|", limit = 2) ?: return null
        return if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) AiSelection(parts[0], parts[1]) else null
    }

    private fun parseModels(raw: String): List<AiModel> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).map {
            arr.getJSONObject(it).let { o ->
                AiModel(
                    id = o.getString("id"),
                    voice = o.optBoolean("v"),
                    chat = o.optBoolean("c"),
                    imageGen = o.optBoolean("ig"),
                    imageEdit = o.optBoolean("ie"),
                    stt = o.optBoolean("stt"),
                    embedding = o.optBoolean("emb"),
                )
            }
        }
    } catch (_: Throwable) { emptyList() }
}
