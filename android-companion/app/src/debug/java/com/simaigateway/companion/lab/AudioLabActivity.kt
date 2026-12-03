package com.simaigateway.companion.lab

import android.Manifest
import android.app.role.RoleManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.telecom.CallAudioState
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.simaigateway.companion.dialer.HelperControl
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Audio Lab: probes every way an unprivileged app might reach SIM call audio.
 * Run the probes while a real call is active (and again when idle, for comparison).
 */
class AudioLabActivity : AppCompatActivity() {

    private lateinit var out: TextView
    private lateinit var scroll: ScrollView

    private val sources = linkedMapOf(
        "MIC" to MediaRecorder.AudioSource.MIC,
        "VOICE_COMMUNICATION" to MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        "VOICE_RECOGNITION" to MediaRecorder.AudioSource.VOICE_RECOGNITION,
        "UNPROCESSED" to MediaRecorder.AudioSource.UNPROCESSED,
        "CAMCORDER" to MediaRecorder.AudioSource.CAMCORDER,
        "VOICE_CALL" to MediaRecorder.AudioSource.VOICE_CALL,
        "VOICE_DOWNLINK" to MediaRecorder.AudioSource.VOICE_DOWNLINK,
        "VOICE_UPLINK" to MediaRecorder.AudioSource.VOICE_UPLINK,
        "REMOTE_SUBMIX" to 8,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        fun btn(label: String, action: () -> Unit) = root.addView(
            Button(this).apply { text = label; setOnClickListener { action() } }
        )
        btn("ANSWER CALL") { answerCall() }
        btn("HANG UP / REJECT") { hangUp() }
        val input = android.widget.EditText(this).apply {
            hint = "Type what to say into the call"
            setText("Hello, this is a test message from my phone.")
        }
        root.addView(input)
        btn("SEND TEXT TO CALL") { sendTextToCall(input.text.toString()) }
        btn("Check helper connection") { checkHelper() }
        // --- PC-free helper start (Wireless debugging) ---
        val pairPort = android.widget.EditText(this).apply {
            hint = "Pairing PORT (from 'Pair with code' dialog)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val pairCode = android.widget.EditText(this).apply {
            hint = "6-digit pairing CODE"; inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        root.addView(pairPort); root.addView(pairCode)
        btn("PAIR via notification (easy)") {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
                LabLog.add("allow notifications, then tap this button again")
            } else PairingFlow.start(this)
        }
        btn("PAIR with typed port+code (manual)") { selfPair(pairPort.text.toString(), pairCode.text.toString()) }
        btn("START HELPER (no PC)") { selfStartHelper() }
        btn("STOP HELPER") { stopHelper() }
        btn("1. Request default dialer role") { requestDialer() }
        btn("2. Grant mic permission") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT), 1) }
        btn("3. Probe all audio sources (2s each)") { probeSources() }
        btn("4. Speaker ON (call route)") { setRoute(CallAudioState.ROUTE_SPEAKER) }
        btn("5. Speaker OFF (earpiece)") { setRoute(CallAudioState.ROUTE_EARPIECE) }
        btn("6. Play test tone into call (voice usage)") { playTone(AudioAttributes.USAGE_VOICE_COMMUNICATION) }
        btn("7. Play test tone into call (media usage)") { playTone(AudioAttributes.USAGE_MEDIA) }
        btn("6b. Speak test phrase (speaker ON + voice usage)") { speakPhrase(AudioAttributes.USAGE_VOICE_COMMUNICATION) }
        btn("7b. Speak test phrase (speaker ON + media usage)") { speakPhrase(AudioAttributes.USAGE_MEDIA) }
        btn("8. Probe Bluetooth profiles") { probeBluetooth() }
        btn("9. Dump audio + call state") { dumpState() }
        btn("Copy log to clipboard") { copyLog() }
        btn("Share log (send to me)") { shareLog() }
        btn("Clear log") { out.text = "" }
        out = TextView(this).apply { textSize = 12f; setTextIsSelectable(true) }
        scroll = ScrollView(this).apply { addView(out) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        LabLog.sink = { line -> runOnUiThread { out.append(line + "\n"); scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) } } }
        LabLog.add("Audio Lab ready. SDK=${Build.VERSION.SDK_INT} ${Build.MANUFACTURER} ${Build.MODEL}")
        if (intent.getBooleanExtra("auto_start_helper", false)) selfStartHelper() // lets the PC trigger a test
        if (intent.getBooleanExtra("auto_stop_helper", false)) stopHelper()
    }

    override fun onDestroy() {
        LabLog.sink = null
        super.onDestroy()
    }

    private var tts: android.speech.tts.TextToSpeech? = null

    private fun selfPair(port: String, code: String) {
        val p = port.trim().toIntOrNull()
        if (p == null || code.trim().length != 6) { LabLog.add("enter the pairing port and the 6-digit code"); return }
        thread {
            try {
                val adb = SelfAdb.get(this)
                val ok = adb.pair("127.0.0.1", p, code.trim())
                LabLog.add(if (ok) "PAIRED. Now tap START HELPER." else "pairing failed (wrong code/port, or code expired)")
            } catch (t: Throwable) {
                LabLog.add("pair error: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun selfStartHelper() {
        thread {
            PairingFlow.status(this, "Starting ... connecting to this phone's debug service")
            val error = HelperControl.start(this)
            PairingFlow.status(
                this,
                if (error == null) "SUCCESS: helper is running. You can send text into calls now." else "FAILED: $error",
            )
        }
    }

    private fun stopHelper() {
        thread {
            if (!helperUp()) { PairingFlow.status(this, "Helper is not running"); return@thread }
            try {
                java.net.Socket().use { s ->
                    s.connect(java.net.InetSocketAddress("127.0.0.1", 8799), 2000)
                    s.soTimeout = 3000
                    val o = java.io.DataOutputStream(s.getOutputStream())
                    o.writeInt(-1); o.writeInt(0); o.flush()
                    try { s.getInputStream().read() } catch (_: Throwable) { }
                }
            } catch (_: Throwable) { }
            Thread.sleep(800)
            PairingFlow.status(this, if (helperUp()) "FAILED: helper is still running" else "Helper STOPPED")
        }
    }

    private fun helperUp(): Boolean = try {
        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", 8799), 1500) }; true
    } catch (_: Throwable) { false }

    private fun checkHelper() {
        thread {
            val up = helperUp()
            PairingFlow.status(this, if (up) "Helper is RUNNING (port 8799)" else "Helper is NOT running")
        }
    }

    /** Local TTS -> WAV -> shell helper -> Telephony Tx (heard by the caller only). */
    private fun sendTextToCall(text: String) {
        if (text.isBlank()) { LabLog.add("nothing to say"); return }
        val file = java.io.File(cacheDir, "tts_out.wav")
        val go = {
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onError(id: String?) { LabLog.add("TTS synth error") }
                override fun onDone(id: String?) { thread { sendWavToHelper(file) } }
            })
            val res = tts?.synthesizeToFile(text, null, file, "send")
            LabLog.add("synthesizing '${text.take(40)}' result=$res")
        }
        if (tts != null) { go(); return }
        tts = android.speech.tts.TextToSpeech(this) { status ->
            if (status == android.speech.tts.TextToSpeech.SUCCESS) go() else LabLog.add("TTS init failed: $status")
        }
    }

    private fun sendWavToHelper(file: java.io.File) {
        try {
            val b = file.readBytes()
            val bb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val channels = bb.getShort(22).toInt()
            val rate = bb.getInt(24)
            var pos = 12; var dataOff = -1; var dataLen = 0
            while (pos + 8 <= b.size) {
                val id = String(b, pos, 4)
                val sz = bb.getInt(pos + 4)
                if (id == "data") { dataOff = pos + 8; dataLen = minOf(sz, b.size - dataOff); break }
                pos += 8 + sz
            }
            if (dataOff < 0) { LabLog.add("bad wav from TTS"); return }
            var pcm = b.copyOfRange(dataOff, dataOff + dataLen)
            if (channels == 2) { // keep left channel only
                val mono = ByteArray(pcm.size / 2)
                for (i in 0 until mono.size / 2) { mono[2 * i] = pcm[4 * i]; mono[2 * i + 1] = pcm[4 * i + 1] }
                pcm = mono
            }
            LabLog.add("TTS ready: ${pcm.size / 2} samples @ ${rate}Hz, sending to helper")
            java.net.Socket().use { s ->
                s.connect(java.net.InetSocketAddress("127.0.0.1", 8799), 2000)
                s.soTimeout = 60000
                val o = java.io.DataOutputStream(s.getOutputStream())
                o.writeInt(rate); o.writeInt(pcm.size); o.write(pcm); o.flush()
                val ack = s.getInputStream().read()
                LabLog.add(if (ack == 1) "played into call" else "helper failed to play (ack=$ack)")
            }
        } catch (t: Throwable) {
            LabLog.add("send failed: ${t.javaClass.simpleName}: ${t.message} (is the helper running?)")
        }
    }

    private fun speakPhrase(usage: Int) {
        setRoute(CallAudioState.ROUTE_SPEAKER)
        val phrase = "Hello, this is the AI assistant. Can you hear me clearly? Please say yes."
        val speak = {
            val attrs = AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            tts?.setAudioAttributes(attrs)
            val res = tts?.speak(phrase, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "lab")
            LabLog.add("speaking phrase, usage=$usage result=$res. Ask the caller what they heard.")
        }
        if (tts != null) { speak(); return }
        tts = android.speech.tts.TextToSpeech(this) { status ->
            if (status == android.speech.tts.TextToSpeech.SUCCESS) speak() else LabLog.add("TTS init failed: $status")
        }
    }

    private fun answerCall() {
        val call = com.simaigateway.companion.dialer.DialerInCallService.currentCall
        if (call == null) { LabLog.add("no call to answer"); return }
        call.answer(android.telecom.VideoProfile.STATE_AUDIO_ONLY)
        LabLog.add("answer() sent")
    }

    private fun hangUp() {
        val call = com.simaigateway.companion.dialer.DialerInCallService.currentCall
        if (call == null) { LabLog.add("no call"); return }
        if (call.state == android.telecom.Call.STATE_RINGING) call.reject(false, null) else call.disconnect()
        LabLog.add("hangup/reject sent")
    }

    private fun copyLog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Audio Lab log", out.text))
        android.widget.Toast.makeText(this, "Log copied", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun shareLog() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Dialo Audio Lab log")
            putExtra(Intent.EXTRA_TEXT, out.text.toString())
        }
        startActivity(Intent.createChooser(send, "Share log"))
    }

    private fun requestDialer() {
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = getSystemService(RoleManager::class.java)
            LabLog.add("dialer role held=${rm.isRoleHeld(RoleManager.ROLE_DIALER)} available=${rm.isRoleAvailable(RoleManager.ROLE_DIALER)}")
            startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_DIALER), 2)
        } else {
            startActivity(Intent(android.telecom.TelecomManager.ACTION_CHANGE_DEFAULT_DIALER)
                .putExtra(android.telecom.TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, packageName))
        }
    }

    private fun probeSources() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            LabLog.add("RECORD_AUDIO not granted"); return
        }
        thread {
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            for ((name, src) in sources) {
                try {
                    val rec = AudioRecord(src, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
                    if (rec.state != AudioRecord.STATE_INITIALIZED) {
                        LabLog.add("$name: init FAILED"); rec.release(); continue
                    }
                    rec.startRecording()
                    val buf = ShortArray(rate / 10)
                    var sum = 0.0; var n = 0; var peak = 0
                    val end = System.currentTimeMillis() + 2000
                    while (System.currentTimeMillis() < end) {
                        val r = rec.read(buf, 0, buf.size)
                        if (r <= 0) break
                        for (i in 0 until r) { val v = buf[i].toInt(); sum += v.toDouble() * v; n++; if (kotlin.math.abs(v) > peak) peak = kotlin.math.abs(v) }
                    }
                    val silenced = if (Build.VERSION.SDK_INT >= 29) rec.activeRecordingConfiguration?.isClientSilenced else null
                    rec.stop(); rec.release()
                    val rms = if (n > 0) sqrt(sum / n) else 0.0
                    LabLog.add("$name: rms=${"%.1f".format(rms)} peak=$peak samples=$n silenced=$silenced")
                } catch (t: Throwable) {
                    LabLog.add("$name: ${t.javaClass.simpleName}: ${t.message}")
                }
            }
            LabLog.add("probe done. rms~0 during a call = blocked/silenced; rms>0 = audio reachable")
        }
    }

    private fun setRoute(route: Int) {
        val svc = com.simaigateway.companion.dialer.DialerInCallService.instance
        if (svc == null) { LabLog.add("no InCallService bound (need dialer role + active call)"); return }
        svc.setAudioRoute(route)
        LabLog.add("setAudioRoute($route)")
    }

    private fun playTone(usage: Int) {
        thread {
            val rate = 16000
            val pcm = ShortArray(rate * 3) { (sin(2 * PI * 440 * it / rate) * 12000).toInt().toShort() }
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.size * 2).build()
            track.write(pcm, 0, pcm.size)
            LabLog.add("playing 3s 440Hz tone, usage=$usage. Ask the other party if they heard it.")
            track.play()
            Thread.sleep(3200); track.release()
        }
    }

    private fun probeBluetooth() {
        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter: BluetoothAdapter? = bm.adapter
        LabLog.add("bluetooth adapter=${adapter != null} enabled=${adapter?.isEnabled}")
        // HEADSET_CLIENT is profile 16 (hidden); on a normal phone this proxy usually never connects.
        for ((name, id) in listOf("HEADSET(AG)" to BluetoothProfile.HEADSET, "HEADSET_CLIENT(hidden)" to 16)) {
            try {
                val ok = adapter?.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        LabLog.add("$name proxy CONNECTED, devices=${proxy.connectedDevices.size}")
                        adapter.closeProfileProxy(profile, proxy)
                    }
                    override fun onServiceDisconnected(profile: Int) {}
                }, id)
                LabLog.add("$name getProfileProxy -> $ok")
            } catch (t: Throwable) {
                LabLog.add("$name: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun dumpState() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        LabLog.add("audio mode=${am.mode} speaker=${am.isSpeakerphoneOn} micMute=${am.isMicrophoneMute} btSco=${am.isBluetoothScoOn}")
        val call = com.simaigateway.companion.dialer.DialerInCallService.currentCall
        LabLog.add("call=${call?.state} handle=${call?.details?.handle}")
        val svc = com.simaigateway.companion.dialer.DialerInCallService.instance
        LabLog.add("callAudioState=${svc?.callAudioState}")
    }
}
