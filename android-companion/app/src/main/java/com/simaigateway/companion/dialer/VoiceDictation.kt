package com.simaigateway.companion.dialer

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

internal enum class DictationPhase {
    IDLE,
    RECORDING,
    TRANSCRIBING,
}

/**
 * Captures 16 kHz mono PCM audio from the microphone and transcribes it via
 * Superlinked SIE (`nvidia/parakeet-tdt-0.6b-v3`) or OpenAI (`whisper-1`).
 */
internal class VoiceDictationController(
    private val scope: CoroutineScope,
) {
    var phase by mutableStateOf(DictationPhase.IDLE)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    val levels = mutableStateListOf<Float>()

    private var recordJob: Job? = null
    private val pcmLock = Any()
    private var pcmOut = ByteArrayOutputStream()

    @SuppressLint("MissingPermission")
    fun start() {
        if (phase != DictationPhase.IDLE) return
        error = null
        levels.clear()
        synchronized(pcmLock) { pcmOut = ByteArrayOutputStream() }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            error = "Microphone unavailable on this device."
            return
        }

        val recorder = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf, 4_096))
                .build()
        } catch (_: SecurityException) {
            error = "Microphone permission is required."
            return
        } catch (_: Exception) {
            error = "Could not start microphone."
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            error = "Could not initialize microphone."
            return
        }

        phase = DictationPhase.RECORDING
        recordJob = scope.launch(Dispatchers.IO) {
            val buf = ShortArray(FRAME_SAMPLES)
            val byteBuf = ByteArray(FRAME_SAMPLES * 2)
            try {
                recorder.startRecording()
                while (isActive) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = buf[i]
                        sumSq += (s.toDouble() * s.toDouble())
                        byteBuf[i * 2] = (s.toInt() and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
                    }
                    synchronized(pcmLock) {
                        pcmOut.write(byteBuf, 0, read * 2)
                    }

                    val rms = sqrt(sumSq / read) / 32768.0
                    val norm = (rms * 7.5).coerceIn(0.06, 1.0).toFloat()
                    withContext(Dispatchers.Main) {
                        if (levels.size >= MAX_WAVE_BARS) levels.removeAt(0)
                        levels.add(norm)
                    }
                }
            } catch (_: CancellationException) {
                // Normal stop/cancel path.
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    error = "Microphone recording interrupted."
                }
            } finally {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
                runCatching { recorder.release() }
            }
        }
    }

    fun cancel() {
        recordJob?.cancel()
        recordJob = null
        synchronized(pcmLock) { pcmOut = ByteArrayOutputStream() }
        levels.clear()
        phase = DictationPhase.IDLE
    }

    fun stopAndTranscribe(
        context: Context,
        onResult: (String) -> Unit,
    ) {
        if (phase != DictationPhase.RECORDING) return
        val job = recordJob
        recordJob = null
        phase = DictationPhase.TRANSCRIBING
        error = null

        scope.launch {
            job?.cancel()
            job?.join()

            val pcm = synchronized(pcmLock) {
                val bytes = pcmOut.toByteArray()
                pcmOut = ByteArrayOutputStream()
                bytes
            }
            levels.clear()

            if (pcm.size < MIN_PCM_BYTES) {
                phase = DictationPhase.IDLE
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                VoiceDictationApi.transcribe(context.applicationContext, pcm)
            }
            phase = DictationPhase.IDLE
            result.onSuccess { text ->
                if (text.isNotBlank()) onResult(text)
            }.onFailure { err ->
                error = err.message ?: "Transcription failed."
            }
        }
    }

    fun dispose() {
        cancel()
    }

    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 640 // 40ms per bar
        private const val MAX_WAVE_BARS = 52
        private const val MIN_PCM_BYTES = SAMPLE_RATE / 4 * 2 // ~250ms
    }
}

private object VoiceDictationApi {
    private const val SIE_STT_MODEL = "nvidia/parakeet-tdt-0.6b-v3"
    private const val OPENAI_STT_MODEL = "whisper-1"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun transcribe(context: Context, pcm: ByteArray): Result<String> {
        AiStore.init(context)
        val endpoint = resolveEndpoint(context)
            ?: return Result.failure(Exception("Select a Speech-to-text model in AI settings, or add a Superlinked SIE or OpenAI key."))

        val wav = wrapWav(pcm, sampleRate = 16_000)
        return if (endpoint.kind == ProviderKind.GEMINI) {
            transcribeGemini(endpoint, wav)
        } else {
            transcribeOpenAiCompat(endpoint, wav)
        }
    }

    private fun transcribeOpenAiCompat(endpoint: SttEndpoint, wav: ByteArray): Result<String> {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", endpoint.model)
            .addFormDataPart(
                "file",
                "dictation.wav",
                wav.toRequestBody("audio/wav".toMediaType()),
            )
            .build()

        val req = Request.Builder()
            .url("${endpoint.baseUrl.trimEnd('/')}/audio/transcriptions")
            .header("Authorization", "Bearer ${endpoint.apiKey}")
            .post(body)
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    }.getOrDefault("").ifBlank { "Speech recognition failed (HTTP ${resp.code})." }
                    Result.failure(Exception(msg))
                } else {
                    val text = JSONObject(raw).optString("text").trim()
                    Result.success(text)
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Could not reach speech recognition service."))
        }
    }

    private fun transcribeGemini(endpoint: SttEndpoint, wav: ByteArray): Result<String> {
        val audioB64 = Base64.encodeToString(wav, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "contents",
            JSONArray().put(
                JSONObject().put(
                    "parts",
                    JSONArray()
                        .put(JSONObject().put("text", "Transcribe this audio verbatim. Return only the spoken words without extra commentary."))
                        .put(
                            JSONObject().put(
                                "inline_data",
                                JSONObject()
                                    .put("mime_type", "audio/wav")
                                    .put("data", audioB64),
                            ),
                        ),
                ),
            ),
        )
        val req = Request.Builder()
            .url("${endpoint.baseUrl.trimEnd('/')}/v1beta/models/${endpoint.model}:generateContent")
            .header("x-goog-api-key", endpoint.apiKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty()
                    }.getOrDefault("").ifBlank { "Speech recognition failed (HTTP ${resp.code})." }
                    Result.failure(Exception(msg))
                } else {
                    val parts = JSONObject(raw)
                        .optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                    val text = buildString {
                        if (parts != null) {
                            for (i in 0 until parts.length()) {
                                val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                                if (t.isNotBlank()) append(t)
                            }
                        }
                    }.trim()
                    Result.success(text)
                }
            }
        } catch (e: Exception) {
            Result.failure(Exception(e.message ?: "Could not reach speech recognition service."))
        }
    }

    private data class SttEndpoint(val kind: ProviderKind, val baseUrl: String, val apiKey: String, val model: String)

    private fun resolveEndpoint(context: Context): SttEndpoint? {
        AiStore.selection(ModelRole.SPEECH_TO_TEXT)?.let { sel ->
            val p = AiStore.provider(sel.providerId)
            val key = p?.let { AiStore.apiKey(context, it.id)?.trim().orEmpty() }.orEmpty()
            if (p != null && key.isNotBlank() && sel.model.isNotBlank()) {
                return SttEndpoint(p.kind, p.baseUrl, key, sel.model)
            }
        }

        val chatProvider = AiStore.selection(ModelRole.CHAT)?.let { sel ->
            AiStore.providers.firstOrNull { it.id == sel.providerId }
        }
        val candidates = buildList {
            if (chatProvider != null) add(chatProvider)
            addAll(AiStore.providers.filter { it.kind == ProviderKind.SIE })
            addAll(AiStore.providers.filter { it.kind == ProviderKind.OPENAI })
        }.distinctBy { it.id }

        for (p in candidates) {
            val key = AiStore.apiKey(context, p.id)?.trim().orEmpty()
            if (key.isBlank()) continue
            return when (p.kind) {
                ProviderKind.SIE -> SttEndpoint(p.kind, p.baseUrl, key, SIE_STT_MODEL)
                ProviderKind.OPENAI -> SttEndpoint(p.kind, p.baseUrl, key, OPENAI_STT_MODEL)
                else -> continue
            }
        }
        return null
    }

    private fun wrapWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val byteRate = sampleRate * 2
        val totalDataLen = pcm.size + 36
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // PCM format
            putShort(1) // mono
            putInt(sampleRate)
            putInt(byteRate)
            putShort(2) // block align
            putShort(16) // bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcm.size)
        }.array()
        return ByteArray(44 + pcm.size).also { out ->
            System.arraycopy(header, 0, out, 0, 44)
            System.arraycopy(pcm, 0, out, 44, pcm.size)
        }
    }
}
