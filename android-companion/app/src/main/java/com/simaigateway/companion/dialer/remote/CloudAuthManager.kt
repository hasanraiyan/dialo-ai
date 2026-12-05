package com.simaigateway.companion.dialer.remote

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.simaigateway.companion.dialer.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Handles Google Sign-In via Android Credential Manager and Dialo backend session tokens.
 * Access JWT is kept in memory; refresh token and device token are persisted encrypted via [SecretStore].
 */
object CloudAuthManager {
    private const val PREFS = "cloud_auth_prefs"
    private const val KEY_BACKEND_URL = "backend_url"
    private const val KEY_SERVER_CLIENT_ID = "server_client_id"
    private const val CRED_FILE = "cloud_auth.enc"
    const val DEFAULT_BACKEND_URL = "https://api.dialo.hasanraiyan.me"
    const val DEFAULT_SERVER_CLIENT_ID = "972041161571-j60886gogtegv51pdrhoo0ku1ke33kq1.apps.googleusercontent.com"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    var signedIn by mutableStateOf(false); private set
    var userEmail by mutableStateOf<String?>(null); private set
    var deviceId by mutableStateOf<String?>(null); private set

    @Volatile private var accessToken: String? = null
    @Volatile private var accessExpiresAtMs: Long = 0L
    @Volatile private var refreshToken: String? = null
    @Volatile private var deviceToken: String? = null
    @Volatile private var loaded = false

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val f = File(ctx.applicationContext.filesDir, CRED_FILE)
            if (f.exists()) {
                runCatching {
                    val raw = SecretStore.open(f.readText()) ?: "{}"
                    val o = JSONObject(raw)
                    refreshToken = o.optString("refresh_token").takeIf { it.isNotBlank() }
                    userEmail = o.optString("email").takeIf { it.isNotBlank() }
                    deviceId = o.optString("device_id").takeIf { it.isNotBlank() }
                    deviceToken = o.optString("device_token").takeIf { it.isNotBlank() }
                    signedIn = refreshToken != null
                }
            }
            loaded = true
        }
    }

    fun backendUrl(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_BACKEND_URL, "")?.trim()?.ifBlank { DEFAULT_BACKEND_URL }
            ?: DEFAULT_BACKEND_URL

    fun setBackendUrl(ctx: Context, url: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_BACKEND_URL, url.trim().trimEnd('/')).apply()
    }

    fun serverClientId(ctx: Context): String =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SERVER_CLIENT_ID, "")?.trim()?.ifBlank { DEFAULT_SERVER_CLIENT_ID }
            ?: DEFAULT_SERVER_CLIENT_ID

    fun setServerClientId(ctx: Context, id: String) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SERVER_CLIENT_ID, id.trim()).apply()
    }

    fun currentDeviceToken(ctx: Context): String? {
        init(ctx)
        return deviceToken
    }

    fun currentDeviceId(ctx: Context): String? {
        init(ctx)
        return deviceId
    }

    internal fun saveDeviceCredentials(ctx: Context, id: String, token: String) {
        init(ctx)
        deviceId = id
        deviceToken = token
        persist(ctx)
    }

    suspend fun signInWithGoogle(activityContext: Context): Result<Unit> = runCatching {
        val app = activityContext.applicationContext
        init(app)
        val base = backendUrl(app)
        require(base.startsWith("https://") || base.startsWith("http://")) {
            "Configure the Dialo Backend URL first."
        }
        val clientId = serverClientId(app)
        require(clientId.isNotBlank()) {
            "Configure the Google Server Client ID first."
        }

        val nonce = withContext(Dispatchers.IO) { requestChallenge(base) }
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(clientId)
            .setNonce(nonce)
            .build()
        val credRequest = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()
        val cm = CredentialManager.create(activityContext)
        val result = cm.getCredential(activityContext, credRequest)
        val googleCred = GoogleIdTokenCredential.createFrom(result.credential.data)
        val idToken = googleCred.idToken

        withContext(Dispatchers.IO) {
            exchangeGoogleToken(app, base, idToken, googleCred.id)
        }
    }

    suspend fun getValidAccessToken(ctx: Context): String? = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        init(app)
        val now = System.currentTimeMillis()
        val current = accessToken
        if (current != null && now + 15_000L < accessExpiresAtMs) {
            return@withContext current
        }
        val rt = refreshToken ?: return@withContext null
        val base = backendUrl(app)
        if (base.isBlank()) return@withContext null

        val body = JSONObject()
            .put("client", "android")
            .put("refresh_token", rt)
            .toString()
            .toRequestBody(JSON_MEDIA)
        val req = Request.Builder().url("$base/api/v1/auth/refresh").post(body).build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 401) {
                clearCredentials(app)
                return@withContext null
            }
            if (!resp.isSuccessful) return@withContext null
            val o = JSONObject(resp.body?.string().orEmpty())
            val nextAt = o.optString("access_token")
            val nextRt = o.optString("refresh_token")
            val expiresIn = o.optLong("expires_in", 300L)
            if (nextAt.isBlank() || nextRt.isBlank()) return@withContext null
            accessToken = nextAt
            accessExpiresAtMs = System.currentTimeMillis() + expiresIn * 1000L
            refreshToken = nextRt
            signedIn = true
            persist(app)
            nextAt
        }
    }

    suspend fun signOut(ctx: Context) = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        init(app)
        val base = backendUrl(app)
        val at = accessToken
        if (base.isNotBlank() && at != null) {
            runCatching {
                val req = Request.Builder()
                    .url("$base/api/v1/auth/logout")
                    .header("Authorization", "Bearer $at")
                    .post("{}".toRequestBody(JSON_MEDIA))
                    .build()
                http.newCall(req).execute().close()
            }
        }
        clearCredentials(app)
    }

    private fun requestChallenge(base: String): String {
        val body = JSONObject().put("client", "android").toString().toRequestBody(JSON_MEDIA)
        val req = Request.Builder().url("$base/api/v1/auth/challenge").post(body).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Challenge failed (${resp.code})")
            return JSONObject(resp.body?.string().orEmpty()).getString("nonce")
        }
    }

    private fun exchangeGoogleToken(ctx: Context, base: String, idToken: String, email: String?) {
        val body = JSONObject()
            .put("client", "android")
            .put("id_token", idToken)
            .put("device_label", Build.MODEL ?: "Android")
            .toString()
            .toRequestBody(JSON_MEDIA)
        val req = Request.Builder().url("$base/api/v1/auth/google").post(body).build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Google sign-in failed (${resp.code})")
            val o = JSONObject(resp.body?.string().orEmpty())
            accessToken = o.getString("access_token")
            accessExpiresAtMs = System.currentTimeMillis() + o.optLong("expires_in", 300L) * 1000L
            refreshToken = o.getString("refresh_token")
            userEmail = email?.takeIf { it.isNotBlank() }
            signedIn = true
            persist(ctx)
        }
    }

    private fun clearCredentials(ctx: Context) {
        accessToken = null
        accessExpiresAtMs = 0L
        refreshToken = null
        deviceId = null
        deviceToken = null
        userEmail = null
        signedIn = false
        runCatching { File(ctx.filesDir, CRED_FILE).delete() }
    }

    private fun persist(ctx: Context) {
        val o = JSONObject()
            .put("refresh_token", refreshToken ?: "")
            .put("email", userEmail ?: "")
            .put("device_id", deviceId ?: "")
            .put("device_token", deviceToken ?: "")
        runCatching {
            File(ctx.filesDir, CRED_FILE).writeText(SecretStore.seal(o.toString()))
        }
    }
}
