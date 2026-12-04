package com.simaigateway.companion.dialer

import okhttp3.HttpUrl
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** An authenticated managed connection supplied by the Dialo session owner. */
internal class DialoCloudSession(val origin: HttpUrl, val accessToken: String) {
    init {
        require(origin.isHttps && origin.encodedPath == "/" && origin.query == null &&
            origin.fragment == null && origin.username.isEmpty() && origin.password.isEmpty())
        require(accessToken.isNotBlank())
    }
}

internal enum class CloudFeature(val wireName: String) {
    CHAT("chat"), LIVE("live"), IMAGES("images"), HISTORY("history"), TRACING("tracing")
}

internal class DialoCloudConfig private constructor(
    val version: Long,
    private val features: Map<CloudFeature, Boolean>,
) {
    fun requireEnabled(feature: CloudFeature) {
        if (features[feature] != true) throw IOException("This Dialo Cloud feature is disabled.")
    }

    companion object {
        fun decode(body: String): DialoCloudConfig {
            try {
                val payload = JSONObject(body)
                val version = when (val raw = payload.get("version")) {
                    is Int -> raw.toLong()
                    is Long -> raw
                    else -> throw JSONException("Invalid version")
                }
                if (version < 0) throw JSONException("Invalid version")
                val flags = payload.getJSONObject("flags")
                val features = CloudFeature.entries.associateWith { feature ->
                    flags.get(feature.wireName) as? Boolean ?: throw JSONException("Invalid flag")
                }
                return DialoCloudConfig(version, features)
            } catch (error: JSONException) {
                throw IOException("Dialo Cloud returned invalid runtime configuration.", error)
            }
        }
    }
}
