package com.simaigateway.companion.dialer

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

data class RecordingItem(
    val file: File,
    val name: String,
    val number: String,
    val timestampMs: Long,
    val durationMs: Long,
    val sizeBytes: Long,
)

/**
 * Local call recording manager and MediaPlayer-backed playback controller.
 * Recordings are stored in app-private `filesDir/recordings`.
 */
object CallRecorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val audioExtensions = setOf("m4a", "wav", "3gp", "aac", "ogg", "mp3")

    private var recorder: MediaRecorder? = null
    private var activeRecordingFile: File? = null
    private var player: MediaPlayer? = null
    private var tickerJob: Job? = null

    val isRecording = MutableStateFlow(false)
    val playingPath = MutableStateFlow<String?>(null)
    val isPlaying = MutableStateFlow(false)
    val positionMs = MutableStateFlow(0)
    val durationMs = MutableStateFlow(0)

    fun recordingsDir(ctx: Context): File =
        File(ctx.filesDir, "recordings").apply { if (!exists()) mkdirs() }

    fun listRecordings(ctx: Context): List<RecordingItem> {
        val dir = recordingsDir(ctx)
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && it.extension.lowercase() in audioExtensions && it.length() > 0L }
            .sortedByDescending { it.lastModified() }
            .map { file -> parseRecording(file) }
    }

    private fun parseRecording(file: File): RecordingItem {
        val stem = file.nameWithoutExtension
        val parts = stem.split("_", limit = 3)
        val parsedTs = if (parts.size >= 2 && parts[0] == "rec") parts[1].toLongOrNull() else null
        val parsedNum = if (parts.size >= 3 && parts[0] == "rec") parts[2].replace("_", " ") else ""
        val duration = readDurationMs(file)
        return RecordingItem(
            file = file,
            name = file.name,
            number = parsedNum,
            timestampMs = parsedTs ?: file.lastModified(),
            durationMs = duration,
            sizeBytes = file.length(),
        )
    }

    private fun readDurationMs(file: File): Long {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            try { mmr.release() } catch (_: Throwable) { }
        }
    }

    fun startRecording(ctx: Context, number: String): Boolean {
        if (isRecording.value) return true
        val safeNumber = number.filter { it.isDigit() || it == '+' }.ifBlank { "unknown" }
        val outFile = File(recordingsDir(ctx), "rec_${System.currentTimeMillis()}_${safeNumber}.m4a")
        val mr = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            // Try VOICE_COMMUNICATION first; some devices restrict VOICE_CALL without privileged uid.
            mr.setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioEncodingBitRate(96_000)
            mr.setAudioSamplingRate(16_000)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            recorder = mr
            activeRecordingFile = outFile
            isRecording.value = true
            true
        } catch (_: Throwable) {
            try { mr.release() } catch (_: Throwable) { }
            try { outFile.delete() } catch (_: Throwable) { }
            recorder = null
            activeRecordingFile = null
            isRecording.value = false
            false
        }
    }

    fun stopRecording(): File? {
        val mr = recorder ?: return null
        val file = activeRecordingFile
        recorder = null
        activeRecordingFile = null
        isRecording.value = false
        return try {
            mr.stop()
            mr.release()
            file?.takeIf { it.exists() && it.length() > 0L }
        } catch (_: Throwable) {
            try { mr.release() } catch (_: Throwable) { }
            try { file?.delete() } catch (_: Throwable) { }
            null
        }
    }

    fun deleteRecording(file: File): Boolean {
        if (playingPath.value == file.absolutePath) stopPlayback()
        return try { file.delete() } catch (_: Throwable) { false }
    }

    fun purgeExpired(ctx: Context, retentionDays: Int): Int {
        if (retentionDays <= 0) return 0
        val cutoff = System.currentTimeMillis() - retentionDays * 86_400_000L
        var removed = 0
        for (item in listRecordings(ctx)) {
            if (item.timestampMs < cutoff && deleteRecording(item.file)) {
                removed++
            }
        }
        return removed
    }

    fun playOrToggle(file: File) {
        val path = file.absolutePath
        if (playingPath.value == path && player != null) {
            val mp = player!!
            if (mp.isPlaying) {
                mp.pause()
                isPlaying.value = false
            } else {
                mp.start()
                isPlaying.value = true
                startTicker()
            }
            return
        }

        stopPlayback()
        val mp = MediaPlayer()
        try {
            mp.setDataSource(path)
            mp.prepare()
            mp.setOnCompletionListener {
                isPlaying.value = false
                positionMs.value = 0
                tickerJob?.cancel()
            }
            mp.start()
            player = mp
            playingPath.value = path
            isPlaying.value = true
            durationMs.value = mp.duration.coerceAtLeast(0)
            positionMs.value = 0
            startTicker()
        } catch (_: Throwable) {
            try { mp.release() } catch (_: Throwable) { }
            stopPlayback()
        }
    }

    fun seekTo(ms: Int) {
        val mp = player ?: return
        try {
            mp.seekTo(ms.coerceIn(0, durationMs.value.coerceAtLeast(0)))
            positionMs.value = mp.currentPosition
        } catch (_: Throwable) { }
    }

    fun stopPlayback() {
        tickerJob?.cancel()
        tickerJob = null
        try { player?.stop() } catch (_: Throwable) { }
        try { player?.release() } catch (_: Throwable) { }
        player = null
        playingPath.value = null
        isPlaying.value = false
        positionMs.value = 0
        durationMs.value = 0
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive && player != null && isPlaying.value) {
                positionMs.value = try { player?.currentPosition ?: 0 } catch (_: Throwable) { 0 }
                delay(250)
            }
        }
    }

    fun shareRecording(ctx: Context, file: File) {
        val uri: Uri = try {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        } catch (_: Throwable) {
            Toast.makeText(ctx, "FileProvider not configured for sharing", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(intent, "Share recording").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
