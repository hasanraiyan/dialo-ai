package com.simaigateway.companion.lab

import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Looper
import android.os.Process
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Experiment: run as the adb shell user (uid 2000), not as an app, and try the privileged call-audio
 * sources. Start it from a PC:
 *   adb shell "CLASSPATH=$(pm path com.simaigateway.companion | cut -d: -f2) app_process / com.simaigateway.companion.lab.ShellAudioProbe"
 */
object ShellAudioProbe {

    private class FakeContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = "com.android.shell"
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): android.content.AttributionSource =
            android.content.AttributionSource.Builder(Process.SHELL_UID).setPackageName("com.android.shell").build()
    }

    const val SERVE_PORT = 8799

    /**
     * Long-running helper: listens on 127.0.0.1:[SERVE_PORT]. Each message is
     * [int sampleRate][int byteLen][PCM16 mono bytes]; it plays that audio into the call (Telephony Tx)
     * and replies with one byte (1 = played, 0 = failed) when playback has finished.
     */
    private fun serve(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val server = java.net.ServerSocket(SERVE_PORT, 4, java.net.InetAddress.getByName("127.0.0.1"))
        println("serving on 127.0.0.1:$SERVE_PORT")
        while (true) {
            val client = server.accept()
            Thread {
                try {
                    val inp = java.io.DataInputStream(client.getInputStream())
                    val out = client.getOutputStream()
                    while (true) {
                        val rate = inp.readInt()
                        val len = inp.readInt()
                        if (rate == -1) { // stop request from the app
                            out.write(1); out.flush()
                            println("stop requested, exiting")
                            System.exit(0)
                        }
                        if (rate == -2) { // live capture: len = audio source (3 = downlink, 2 = uplink); streams PCM16 16 kHz mono
                            capture(ctx, len, out)
                            break
                        }
                        if (rate == -3) { // live playback into the call: len = sample rate; then [int n][bytes] frames, n=-1 flush, n=0 end
                            playStream(am, len, inp)
                            break
                        }
                        if (len <= 0 || len > 20_000_000) break
                        val bytes = ByteArray(len)
                        inp.readFully(bytes)
                        val ok = playToTelephony(am, bytes, rate)
                        out.write(if (ok) 1 else 0); out.flush()
                    }
                } catch (t: Throwable) {
                    println("client ended: ${t.javaClass.simpleName}")
                } finally { try { client.close() } catch (_: Throwable) {} }
            }.start()
        }
    }

    /** Streams live call audio (PCM16, 16 kHz, mono) to [out] until the client disconnects or the call ends. */
    private fun capture(ctx: Context, src: Int, out: java.io.OutputStream) {
        val rate = 16000
        var rec: AudioRecord? = null
        try {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val builder = AudioRecord.Builder().setAudioSource(src).setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            ).setBufferSizeInBytes(maxOf(min, rate * 2))
            AudioRecord.Builder::class.java.getMethod("setContext", Context::class.java).invoke(builder, ctx)
            rec = builder.build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) { println("capture src=$src init FAILED"); return }
            rec.startRecording()
            println("capture src=$src started")
            val buf = ByteArray(rate / 10 * 2) // 100 ms
            while (true) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) break
                out.write(buf, 0, n); out.flush()
            }
        } catch (t: Throwable) {
            println("capture src=$src ended: ${t.javaClass.simpleName}")
        } finally {
            try { rec?.stop() } catch (_: Throwable) {}
            try { rec?.release() } catch (_: Throwable) {}
        }
    }

    /** One continuous AudioTrack routed to Telephony Tx; frames are written as they arrive so speech starts at once. */
    private fun playStream(am: android.media.AudioManager, rate: Int, inp: java.io.DataInputStream) {
        var track: android.media.AudioTrack? = null
        try {
            val tx = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == 18 }
                ?: run { println("playStream: no telephony device"); return }
            val min = android.media.AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = android.media.AudioTrack.Builder()
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, rate / 2 * 2)) // about 0.5 s
                .setTransferMode(android.media.AudioTrack.MODE_STREAM).build()
            track.setPreferredDevice(tx)
            track.play()
            println("playStream started @${rate}Hz")
            while (true) {
                val n = inp.readInt()
                if (n == 0) break
                if (n == -1) { track.pause(); track.flush(); track.play(); continue } // drop queued speech now
                if (n < 0 || n > 4_000_000) break
                val bytes = ByteArray(n)
                inp.readFully(bytes)
                track.write(bytes, 0, n)
            }
        } catch (t: Throwable) {
            println("playStream ended: ${t.javaClass.simpleName}")
        } finally {
            try { track?.stop() } catch (_: Throwable) {}
            try { track?.release() } catch (_: Throwable) {}
        }
    }

    @Synchronized
    private fun playToTelephony(am: android.media.AudioManager, pcmBytes: ByteArray, rate: Int): Boolean {
        return try {
            val tx = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == 18 }
                ?: run { println("no telephony device"); return false }
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcmBytes.size).setTransferMode(android.media.AudioTrack.MODE_STATIC).build()
            track.setPreferredDevice(tx)
            track.write(pcmBytes, 0, pcmBytes.size)
            track.play()
            val ms = pcmBytes.size / 2 * 1000L / rate
            println("playing ${ms}ms @${rate}Hz to telephony tx")
            Thread.sleep(ms + 250)
            track.release()
            true
        } catch (t: Throwable) {
            println("play failed: ${t.javaClass.simpleName}: ${t.message}"); false
        }
    }

    /** Lists output devices, then plays a beep pattern routed straight to the Telephony Tx device. */
    private fun inject(ctx: Context, seconds: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        for (d in outs) println("out device: id=${d.id} type=${d.type} name=${d.productName}")
        val tx = outs.firstOrNull { it.type == 18 /* TYPE_TELEPHONY */ }
        if (tx == null) { println("NO telephony output device exposed to this process"); return }
        println("using telephony device id=${tx.id}")
        val rate = 16000
        // 0.4s beep, 0.4s gap, alternating 600Hz / 1000Hz so the caller can describe it.
        val pcm = ShortArray(rate * seconds) { i ->
            val t = i / rate.toDouble(); val slot = (t / 0.4).toInt()
            if (slot % 2 == 1) 0 else (kotlin.math.sin(2 * Math.PI * (if ((slot / 2) % 2 == 0) 600 else 1000) * t) * 14000).toInt().toShort()
        }
        try {
            val track = android.media.AudioTrack.Builder()
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()
                )
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.size * 2).build()
            val ok = track.setPreferredDevice(tx)
            println("setPreferredDevice -> $ok, routed=${track.routedDevice?.type}")
            track.write(pcm, 0, pcm.size)
            track.play()
            println("playing ${seconds}s beep pattern to telephony tx ...")
            Thread.sleep(seconds * 1000L + 300)
            println("routed device while playing: ${track.routedDevice?.type}")
            track.release()
        } catch (t: Throwable) {
            println("inject failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** Records VOICE_DOWNLINK, VOICE_UPLINK and VOICE_CALL simultaneously to WAV files in /data/local/tmp. */
    private fun recordWavs(ctx: Context, rate: Int, seconds: Int) {
        val targets = listOf("downlink" to 3, "uplink" to 2, "call" to 4)
        val recs = ArrayList<Triple<String, AudioRecord, java.io.ByteArrayOutputStream>>()
        for ((name, src) in targets) {
            try {
                val builder = AudioRecord.Builder().setAudioSource(src).setAudioFormat(
                    AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
                ).setBufferSizeInBytes(rate * 4)
                AudioRecord.Builder::class.java.getMethod("setContext", Context::class.java).invoke(builder, ctx)
                val r = builder.build()
                if (r.state == AudioRecord.STATE_INITIALIZED) recs.add(Triple(name, r, java.io.ByteArrayOutputStream()))
                else println("$name: init FAILED")
            } catch (t: Throwable) { println("$name: $t") }
        }
        recs.forEach { it.second.startRecording() }
        println("recording ${seconds}s ...")
        val buf = ByteArray(rate / 5 * 2)
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            for ((_, r, sink) in recs) { val n = r.read(buf, 0, buf.size); if (n > 0) sink.write(buf, 0, n) }
        }
        for ((name, r, sink) in recs) {
            r.stop(); r.release()
            val pcm = sink.toByteArray()
            val path = "/data/local/tmp/lab_$name.wav"
            java.io.FileOutputStream(path).use { f -> f.write(wavHeader(pcm.size, rate)); f.write(pcm) }
            println("saved $path (${pcm.size} bytes)")
        }
    }

    private fun wavHeader(dataLen: Int, rate: Int): ByteArray {
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + dataLen).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(dataLen)
        return b.array()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        println("ShellAudioProbe uid=${Process.myUid()} (shell=2000)")
        Looper.prepareMainLooper()
        val ctx: Context = try {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            FakeContext(at.getMethod("getSystemContext").invoke(thread) as Context)
        } catch (t: Throwable) {
            println("context setup failed: $t"); return
        }

        val rate = 16000
        if (args.isNotEmpty() && args[0] == "serve") {
            serve(ctx)
            System.exit(0)
        }
        if (args.isNotEmpty() && args[0] == "inject") {
            inject(ctx, args.getOrNull(1)?.toIntOrNull() ?: 5)
            System.exit(0)
        }
        if (args.isNotEmpty() && args[0] == "record") {
            recordWavs(ctx, rate, args.getOrNull(1)?.toIntOrNull() ?: 10)
            System.exit(0)
        }
        val sources = listOf("VOICE_DOWNLINK" to 3, "VOICE_CALL" to 4, "VOICE_UPLINK" to 2, "REMOTE_SUBMIX" to 8)
        for ((name, src) in sources) {
            try {
                val builder = AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder().setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
                    )
                    .setBufferSizeInBytes(rate * 2)
                try {
                    AudioRecord.Builder::class.java.getMethod("setContext", Context::class.java).invoke(builder, ctx)
                } catch (t: Throwable) {
                    println("$name: setContext unavailable ($t)")
                }
                val rec = builder.build()
                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    println("$name: init FAILED"); rec.release(); continue
                }
                rec.startRecording()
                val buf = ShortArray(rate / 10)
                var sum = 0.0; var n = 0; var peak = 0
                val end = System.currentTimeMillis() + 3000
                while (System.currentTimeMillis() < end) {
                    val r = rec.read(buf, 0, buf.size)
                    if (r <= 0) break
                    for (i in 0 until r) { val v = buf[i].toInt(); sum += v.toDouble() * v; n++; if (abs(v) > peak) peak = abs(v) }
                }
                rec.stop(); rec.release()
                println("$name: rms=${"%.1f".format(if (n > 0) sqrt(sum / n) else 0.0)} peak=$peak samples=$n")
            } catch (t: Throwable) {
                println("$name: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        println("done")
        System.exit(0)
    }
}
