package com.simaigateway.companion.dialer

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.mutableStateOf
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.simaigateway.companion.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal

internal object DialoCloud {
    private const val SESSION = "dialo_cloud_refresh_session"
    private const val PREFIX = "dialo-cloud:"
    private val origin = "https://api.dialo.hasanraiyan.me".toHttpUrl()
    internal val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
    private val json = "application/json".toMediaType()
    private const val CACHE_TTL_MS = 5 * 60_000L
    private val lock = Mutex()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var cached: Access? = null
    @Volatile private var cachedConfig: CachedConfig? = null
    @Volatile private var configRefreshInFlight = false
    @Volatile private var cachedPreferences: CachedPreferences? = null
    @Volatile private var prefsRefreshInFlight = false
    val revision = mutableStateOf(0)

    private data class Access(val id: String, val token: String, val expires: Long)
    private data class CachedConfig(val origin: HttpUrl, val config: DialoCloudConfig, val fetchedAtMs: Long)
    private data class CachedPreferences(val prefs: JSONObject, val fetchedAtMs: Long)
    data class Model(val id: String, val name: String, val capabilities: Set<String>)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("dialo_cloud_settings", Context.MODE_PRIVATE)
    fun enabled(ctx: Context): Boolean {
        revision.value
        return prefs(ctx).getBoolean("enabled", false)
    }

    fun setEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean("enabled", enabled).apply()
        revision.value++
    }

    fun signedIn(ctx: Context): Boolean {
        revision.value
        return prefs(ctx).contains("session")
    }

    fun isCurrentSession(ctx: Context, id: String) = prefs(ctx).getString("session", null) == id

    fun select(ctx: Context, role: ModelRole, model: String) {
        prefs(ctx).edit().putString(role.name, model).apply()
        revision.value++
    }

    fun selection(ctx: Context, role: ModelRole): AiSelection? {
        revision.value
        val id = prefs(ctx).getString("session", null) ?: return null
        val model = prefs(ctx).getString(role.name, null) ?: return null
        return AiSelection(PREFIX + id, model)
    }

    fun managed(selection: AiSelection) = selection.providerId.startsWith(PREFIX)
    fun provider(selection: AiSelection) =
        AiProvider(selection.providerId, "Dialo Cloud", ProviderKind.COMPATIBLE, origin.resolve("/v1")!!.toString())

    private fun clear(ctx: Context) {
        cached = null
        cachedConfig = null
        cachedPreferences = null
        SecretStore.remove(ctx, SESSION)
        prefs(ctx).edit().remove("session").apply()
        revision.value++
    }

    private fun install(ctx: Context, response: JSONObject): Access {
        val id = response.getString("session_id")
        val access = Access(id, response.getString("access_token"),
            SystemClock.elapsedRealtime() + response.getLong("expires_in") * 1000)
        SecretStore.put(ctx, SESSION, response.getString("refresh_token"), durable = true)
        prefs(ctx).edit().putString("session", id).apply()
        cached = access
        cachedPreferences = null
        revision.value++
        return access
    }

    private suspend fun access(ctx: Context, expected: String? = null): Access = lock.withLock {
        val id = prefs(ctx).getString("session", null)
        if (id == null || (expected != null && expected != PREFIX + id)) {
            throw IOException("Sign in to the Dialo Cloud session used for this request.")
        }
        cached?.takeIf { it.id == id && it.expires > SystemClock.elapsedRealtime() + 30_000 }?.let {
            return@withLock it
        }
        val refresh = withContext(Dispatchers.IO) { SecretStore.get(ctx, SESSION) }
        if (refresh == null) {
            clear(ctx)
            throw IOException("Your Dialo Cloud session ended. Sign in again.")
        }
        try {
            // The server consumes this token once. Complete rotation even if the screen closes.
            withContext(NonCancellable + Dispatchers.IO) {
                val response = request("/auth/refresh", "POST", androidBody().put("refresh_token", refresh))
                install(ctx, JSONObject(response))
            }
        } catch (error: CloudHttpError) {
            if (error.status == 401) clear(ctx)
            throw error
        }
    }

    suspend fun session(ctx: Context, selection: AiSelection): DialoCloudSession {
        if (!enabled(ctx)) throw IOException("Enable Dialo Cloud to use this model.")
        return DialoCloudSession(origin, access(ctx, selection.providerId).token)
    }

    private fun androidBody() = JSONObject().put("client", "android")

    private suspend fun googleToken(ctx: Context, nonce: String): String {
        val clientId = BuildConfig.DIALO_GOOGLE_CLIENT_ID
        if (clientId.isBlank()) throw IOException("Google sign-in is unavailable in this build.")
        val option = GetGoogleIdOption.Builder().setServerClientId(clientId)
            .setFilterByAuthorizedAccounts(false).setNonce(nonce).build()
        val result = CredentialManager.create(ctx).getCredential(ctx,
            GetCredentialRequest.Builder().addCredentialOption(option).build())
        return GoogleIdTokenCredential.createFrom(result.credential.data).idToken
    }

    suspend fun signIn(ctx: Context) {
        val nonce = JSONObject(request("/auth/challenge", "POST", androidBody())).getString("nonce")
        val token = googleToken(ctx, nonce)
        lock.withLock {
            withContext(NonCancellable + Dispatchers.IO) {
                val response = request("/auth/google", "POST", androidBody().put("id_token", token)
                    .put("device_label", "Dialo Android"))
                install(ctx, JSONObject(response))
            }
        }
    }

    suspend fun account(ctx: Context, path: String, method: String = "GET", body: JSONObject? = null): String {
        val access = access(ctx)
        val response = try {
            request(path, method, body, access.token)
        } catch (error: CloudHttpError) {
            if (error.status != 401) throw error
            lock.withLock { if (cached == access) cached = null }
            val renewed = access(ctx, PREFIX + access.id)
            request(path, method, body, renewed.token)
        }
        if (path == "/preferences") {
            runCatching { JSONObject(response) }.getOrNull()?.let {
                cachedPreferences = CachedPreferences(it, SystemClock.elapsedRealtime())
            }
        }
        return response
    }

    suspend fun logout(ctx: Context) {
        val id = prefs(ctx).getString("session", null)
        withContext(NonCancellable) {
            account(ctx, "/auth/logout", "POST")
            lock.withLock { if (prefs(ctx).getString("session", null) == id) clear(ctx) }
        }
    }

    suspend fun deleteAccount(ctx: Context) {
        val access = access(ctx)
        val nonce = JSONObject(request("/auth/deletion-challenge", "POST", token = access.token)).getString("nonce")
        val token = googleToken(ctx, nonce)
        withContext(NonCancellable) {
            val current = access(ctx, PREFIX + access.id)
            request("/me", "DELETE", JSONObject().put("id_token", token), current.token)
            lock.withLock { if (prefs(ctx).getString("session", null) == access.id) clear(ctx) }
        }
    }

    fun cachedConfig(origin: HttpUrl): DialoCloudConfig? =
        cachedConfig?.takeIf { it.origin == origin }?.config

    fun refreshConfigIfNeeded(session: DialoCloudSession) {
        val entry = cachedConfig
        val fresh = entry != null && entry.origin == session.origin &&
            SystemClock.elapsedRealtime() - entry.fetchedAtMs < CACHE_TTL_MS
        if (fresh || configRefreshInFlight) return
        configRefreshInFlight = true
        backgroundScope.launch {
            try {
                val request = Request.Builder().url(session.origin.resolve("/api/v1/config")!!)
                    .header("Authorization", "Bearer ${session.accessToken}").build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val body = response.body?.source() ?: return@use
                    if (body.request(8193L)) return@use
                    val config = DialoCloudConfig.decode(body.readUtf8())
                    cachedConfig = CachedConfig(session.origin, config, SystemClock.elapsedRealtime())
                }
            } catch (_: Throwable) {
            } finally {
                configRefreshInFlight = false
            }
        }
    }

    fun cachedPreferences(): JSONObject? = cachedPreferences?.prefs

    fun refreshPreferencesIfNeeded(session: DialoCloudSession) {
        val entry = cachedPreferences
        val fresh = entry != null && SystemClock.elapsedRealtime() - entry.fetchedAtMs < CACHE_TTL_MS
        if (fresh || prefsRefreshInFlight) return
        prefsRefreshInFlight = true
        backgroundScope.launch {
            try {
                preferences(session)
            } catch (_: Throwable) {
            } finally {
                prefsRefreshInFlight = false
            }
        }
    }

    suspend fun preferences(session: DialoCloudSession): JSONObject =
        JSONObject(request("/preferences", token = session.accessToken)).also {
            cachedPreferences = CachedPreferences(it, SystemClock.elapsedRealtime())
        }

    suspend fun trace(session: DialoCloudSession, span: JSONObject) {
        request("/traces/ingest", "POST", JSONObject().put("spans", JSONArray().put(span)), session.accessToken)
    }

    suspend fun saveExchange(session: DialoCloudSession, user: String, answer: String) {
        val messages = JSONArray()
            .put(JSONObject().put("role", "user").put("content", user.take(8_000)))
            .put(JSONObject().put("role", "assistant").put("content", answer.take(8_000)))
        request("/conversations", "POST", JSONObject().put("title", "Dialo chat").put("messages", messages),
            session.accessToken)
    }

    suspend fun models(): List<Model> {
        val entries = JSONArray(request("/models"))
        return List(entries.length()) { entries.getJSONObject(it) }.filter { it.getBoolean("available") }.map {
            val caps = it.getJSONArray("capabilities")
            Model(it.getString("id"), it.getString("display_name"), List(caps.length(), caps::getString).toSet())
        }
    }

    fun credits(value: String): String = BigDecimal(value).movePointLeft(6).stripTrailingZeros().toPlainString()

    private suspend fun request(path: String, method: String = "GET", body: JSONObject? = null, token: String? = null): String =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(origin.resolve("/api/v1$path")!!)
                .method(method, when {
                    body != null -> body.toString().toRequestBody(json)
                    method == "POST" -> ByteArray(0).toRequestBody()
                    else -> null
                })
            if (token != null) request.header("Authorization", "Bearer $token")
            val response = try {
                http.newCall(request.build()).execute()
            } catch (error: IOException) {
                throw IOException("Can't reach Dialo Cloud. Check your connection and try again.", error)
            }
            response.use {
                if (!it.isSuccessful) throw CloudHttpError(it.code)
                val source = it.body?.source() ?: return@use ""
                if (source.request(1_048_577)) throw IOException("Dialo Cloud returned too much data.")
                source.readUtf8()
            }
        }
}

internal class CloudHttpError(val status: Int) : IOException(when (status) {
    401 -> "Your Dialo Cloud session expired or was revoked. Sign in again if the problem persists."
    402 -> "You don't have enough Dialo Cloud credits."
    403 -> "This action is unavailable for your Dialo Cloud account."
    404 -> "This Dialo Cloud model or resource is unavailable."
    429 -> "Dialo Cloud usage limit reached. Try again later."
    else -> "Dialo Cloud could not complete the request (HTTP $status)."
})
