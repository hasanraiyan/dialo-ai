package com.simaigateway.companion.dialer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Who the voice AI is on a call. Versioned: every save keeps the previous one so it can be restored. */
data class Persona(
    val ownerName: String = "",
    val tone: String = "Warm, polite and brief",
    val language: String = "Match the caller's language (English or Hindi)",
    val voice: String = "",
    val gender: String = "",
    val facts: String = "",
    val rules: String = "",
    val disclosure: Boolean = true,
    val maxMinutes: Int = 10,
    val assistantName: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("owner", ownerName).put("tone", tone).put("language", language)
        .put("voice", voice).put("gender", gender).put("facts", facts).put("rules", rules)
        .put("disclosure", disclosure).put("max", maxMinutes).put("assistant_name", assistantName)

    companion object {
        fun fromJson(o: JSONObject) = Persona(
            o.optString("owner"), o.optString("tone", "Warm, polite and brief"),
            o.optString("language", "Match the caller's language (English or Hindi)"), o.optString("voice"),
            o.optString("gender"), o.optString("facts"), o.optString("rules"),
            o.optBoolean("disclosure", true), o.optInt("max", 10), o.optString("assistant_name")
        )
    }
}

object AiPersonaStore {
    val VOICES = listOf("Puck", "Charon", "Kore", "Fenrir", "Aoede", "Leda", "Orus", "Zephyr")
    val VOICE_GENDERS = mapOf(
        "Kore" to "Female",
        "Aoede" to "Female",
        "Leda" to "Female",
        "Zephyr" to "Female",
        "Puck" to "Male",
        "Charon" to "Male",
        "Fenrir" to "Male",
        "Orus" to "Male",
    )
    private const val FILE = "ai_persona"

    var current by mutableStateOf(Persona()); private set
    /** Newest first: (saved at, persona). */
    var versions by mutableStateOf<List<Pair<Long, Persona>>>(emptyList()); private set

    @Volatile private var loaded = false
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val p = prefs(ctx)
            current = try { Persona.fromJson(JSONObject(p.getString("current", "{}"))) } catch (_: Throwable) { Persona() }
            versions = try {
                val a = JSONArray(p.getString("versions", "[]"))
                (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getLong("t") to Persona.fromJson(o.getJSONObject("p")) } }
            } catch (_: Throwable) { emptyList() }
            loaded = true
        }
    }

    fun save(ctx: Context, next: Persona) {
        init(ctx)
        if (next == current) return
        versions = (listOf(System.currentTimeMillis() to current) + versions).take(10)
        current = next
        persist(ctx)
    }

    internal fun hasChatDecision(ctx: Context, id: String): Boolean =
        prefs(ctx).getBoolean("chat_change_$id", false)

    internal fun applyChatDecision(ctx: Context, change: ChatInterrupt) {
        init(ctx)
        val prefs = prefs(ctx)
        val receipt = "chat_change_${change.proposalId}"
        if (prefs.getBoolean(receipt, false)) return
        val before = Persona.fromJson(change.payload.getJSONObject("before"))
        val next = Persona.fromJson(change.payload.getJSONObject("after"))
        require(current == before) { "The persona changed since review. Request a new change." }
        val nextVersions = if (next == current) versions else (listOf(System.currentTimeMillis() to current) + versions).take(10)
        val saved = prefs.edit().putString("current", next.toJson().toString())
            .putString("versions", encodeVersions(nextVersions)).putBoolean(receipt, true).commit()
        if (!saved) {
            prefs.edit().putString("current", current.toJson().toString())
                .putString("versions", encodeVersions(versions)).remove(receipt).apply()
            error("Couldn't save the approved persona change.")
        }
        versions = nextVersions
        current = next
    }

    private fun encodeVersions(list: List<Pair<Long, Persona>>): String = JSONArray().apply {
        list.forEach { (t, p) -> put(JSONObject().put("t", t).put("p", p.toJson())) }
    }.toString()

    private fun persist(ctx: Context) {
        prefs(ctx).edit().putString("current", current.toJson().toString())
            .putString("versions", encodeVersions(versions)).apply()
    }
}

private class VoicePreviewPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val audioExec = Executors.newSingleThreadExecutor()
    private var client: GeminiLiveClient? = null
    private var track: AudioTrack? = null
    @Volatile private var gen = 0

    var loading by mutableStateOf(false); private set
    var playing by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    fun start(ctx: Context, draft: Persona) {
        stop()
        val problem = AiCallSession.notReady(ctx)
        if (problem != null) { error = problem; return }
        val sel = AiStore.voice ?: run { error = "Choose a voice model in AI settings."; return }
        val key = AiStore.apiKey(ctx, sel.providerId).orEmpty()
        val myGen = ++gen
        error = null
        loading = true
        playing = false

        val owner = draft.ownerName.trim().ifEmpty { "the phone's owner" }
        val resolvedGender = AiPersonaStore.VOICE_GENDERS[draft.voice] ?: draft.gender
        val genderLine = when (resolvedGender) {
            "Female" -> "Speak as a female assistant using feminine first-person grammar. "
            "Male" -> "Speak as a male assistant using masculine first-person grammar. "
            else -> ""
        }
        val sys = "You are a phone assistant for $owner. Tone: ${draft.tone}. Language: ${draft.language}. $genderLine" +
            "Speak one short, natural greeting sentence."

        val c = GeminiLiveClient(
            apiKey = key,
            model = sel.model,
            system = sys,
            tools = emptyList(),
            voice = draft.voice,
            cb = object : LiveCallbacks {
                override fun onReady() {
                    if (gen != myGen) return
                    client?.sendText("Say a friendly 1-sentence greeting introducing yourself as $owner's phone assistant.")
                }

                override fun onAudio(pcm24k: ByteArray) {
                    if (gen != myGen) return
                    main.post { if (gen == myGen) { loading = false; playing = true } }
                    audioExec.execute {
                        if (gen != myGen) return@execute
                        ensureTrack()?.let { t ->
                            try { t.write(pcm24k, 0, pcm24k.size) } catch (_: Throwable) { releaseTrack() }
                        }
                    }
                }

                override fun onCallerText(text: String) {}
                override fun onAiText(text: String) {}
                override fun onInterrupted() {}
                override fun onTurnComplete() {
                    if (gen != myGen) return
                    audioExec.execute {
                        if (gen == myGen) main.postDelayed({ if (gen == myGen) stop() }, 350)
                    }
                }

                override fun onToolCall(id: String, name: String, args: JSONObject) {}
                override fun onClosed(reason: String?) {
                    main.post {
                        if (gen == myGen) {
                            val hadAudio = playing
                            stop()
                            if (!hadAudio && !reason.isNullOrBlank()) error = reason
                        }
                    }
                }
            }
        )
        client = c
        c.connect()
    }

    fun stop() {
        gen++
        loading = false
        playing = false
        val c = client
        client = null
        try { c?.close() } catch (_: Throwable) {}
        audioExec.execute { releaseTrack() }
    }

    private fun ensureTrack(): AudioTrack? {
        track?.let { return it }
        return try {
            val sr = 24000
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4800)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            t.play()
            track = t
            t
        } catch (_: Throwable) { null }
    }

    private fun releaseTrack() {
        val t = track ?: return
        track = null
        try { t.pause() } catch (_: Throwable) {}
        try { t.flush() } catch (_: Throwable) {}
        try { t.release() } catch (_: Throwable) {}
    }
}

/** Settings → AI → Persona. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiPersonaScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = LocalDialerColors.current
    LaunchedEffect(Unit) { AiPersonaStore.init(ctx) }
    val saved = AiPersonaStore.current
    var draft by remember(saved) { mutableStateOf(saved) }
    val preview = remember { VoicePreviewPlayer() }
    DisposableEffect(Unit) { onDispose { preview.stop() } }
    BackHandler { preview.stop(); onBack() }
    val fmt = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }

    val inputStyle = TextStyle(color = c.text, fontSize = 15.sp, lineHeight = 20.sp)

    Surface(Modifier.fillMaxSize(), color = c.bg) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { preview.stop(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                Text("AI persona", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text, modifier = Modifier.padding(start = 8.dp))
            }

            LazyColumn(Modifier.fillMaxSize()) {
                item { SectionLabel("Identity") }
                item {
                    CardRow(0, 4, Modifier, dividerInset = 24) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            Text("Call assistant name", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.subtext)
                            Spacer(Modifier.height(4.dp))
                            PersonaInput(draft.assistantName, { draft = draft.copy(assistantName = it.take(80)) }, "Optional display name", inputStyle, singleLine = true)
                        }
                    }
                    CardRow(1, 4, Modifier, dividerInset = 24) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            Text("Your name", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.subtext)
                            Spacer(Modifier.height(4.dp))
                            PersonaInput(draft.ownerName, { draft = draft.copy(ownerName = it) }, "Who the AI speaks for", inputStyle, singleLine = true)
                        }
                    }
                    CardRow(2, 4, Modifier, dividerInset = 24) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            Text("Tone", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.subtext)
                            Spacer(Modifier.height(4.dp))
                            PersonaInput(draft.tone, { draft = draft.copy(tone = it) }, "e.g. Warm, polite and brief", inputStyle, singleLine = true)
                        }
                    }
                    CardRow(3, 4, Modifier, dividerInset = 24) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            Text("Language", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.subtext)
                            Spacer(Modifier.height(4.dp))
                            PersonaInput(draft.language, { draft = draft.copy(language = it) }, "e.g. English or Hindi", inputStyle, singleLine = true)
                        }
                    }
                }

                item { SectionLabel("Voice") }
                item {
                    CardRow(0, 2, Modifier, dividerInset = 24) {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DialerPillChip("Default", selected = draft.voice.isBlank()) {
                                preview.stop()
                                draft = draft.copy(voice = "", gender = "")
                            }
                            AiPersonaStore.VOICES.forEach { v ->
                                val hint = AiPersonaStore.VOICE_GENDERS[v]?.firstOrNull()?.let { " · $it" }.orEmpty()
                                DialerPillChip("$v$hint", selected = draft.voice == v) {
                                    preview.stop()
                                    draft = draft.copy(voice = v, gender = AiPersonaStore.VOICE_GENDERS[v].orEmpty())
                                }
                            }
                        }
                    }
                    CardRow(1, 2, Modifier, dividerInset = 24) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Voice preview", fontSize = 15.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = when {
                                    preview.error != null -> preview.error!!
                                    preview.loading -> "Connecting…"
                                    preview.playing -> "Playing sample…"
                                    else -> "Hear ${draft.voice.ifBlank { "default" }} voice live"
                                }
                                Text(
                                    sub,
                                    fontSize = 12.sp,
                                    color = if (preview.error != null) c.red else c.subtext,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val active = preview.loading || preview.playing
                            FilledTonalButton(
                                onClick = { if (active) preview.stop() else preview.start(ctx, draft) },
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = c.accent.copy(alpha = if (c.isDark) 0.22f else 0.14f),
                                    contentColor = c.accent,
                                ),
                            ) {
                                if (preview.loading) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = c.accent)
                                } else {
                                    Icon(if (preview.playing) Icons.Filled.Stop else Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(if (active) "Stop" else "Preview", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                item { SectionLabel("Call Behavior") }
                item {
                    CardRow(0, 4, Modifier, dividerInset = 24) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            Text("Shareable facts", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.subtext)
                            Spacer(Modifier.height(4.dp))
                            PersonaInput(
                                draft.facts, { draft = draft.copy(facts = it) },
                                "e.g. Free after 6pm; office closed Fridays", inputStyle, minLines = 2
                            )
                        }
                    }
                    CardRow(1, 4, Modifier, dividerInset = 24) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
                            Text("Extra rules", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.subtext)
                            Spacer(Modifier.height(4.dp))
                            PersonaInput(
                                draft.rules, { draft = draft.copy(rules = it) },
                                "e.g. Never discuss prices; ask for callback number", inputStyle, minLines = 2
                            )
                        }
                    }
                    CardRow(2, 4, Modifier.clickable { draft = draft.copy(disclosure = !draft.disclosure) }, dividerInset = 24) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Tell the caller it's an AI", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Recommended · Discloses AI at start", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Switch(draft.disclosure, { draft = draft.copy(disclosure = it) })
                        }
                    }
                    CardRow(3, 4, Modifier, dividerInset = 24) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text("Max call minutes", fontSize = 16.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Hands back to you after limit", fontSize = 13.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            BasicTextField(
                                value = draft.maxMinutes.toString(),
                                onValueChange = {
                                    draft = draft.copy(maxMinutes = it.filter(Char::isDigit).take(3).toIntOrNull()?.coerceIn(1, 120) ?: 10)
                                },
                                singleLine = true,
                                textStyle = inputStyle.copy(fontWeight = FontWeight.SemiBold, color = c.accent),
                                cursorBrush = SolidColor(c.accent),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(44.dp)
                            )
                        }
                    }
                }

                item {
                    Button(
                        onClick = { AiPersonaStore.save(ctx, draft) },
                        enabled = draft != saved,
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp).height(48.dp)
                    ) {
                        Text(if (draft != saved) "Save persona" else "Saved", fontWeight = FontWeight.SemiBold)
                    }
                }

                val versions = AiPersonaStore.versions
                if (versions.isNotEmpty()) {
                    item { SectionLabel("Earlier versions") }
                    itemsIndexed(versions) { idx, (t, p) ->
                        CardRow(idx, versions.size, Modifier, dividerInset = 24) {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(fmt.format(Date(t)), fontSize = 15.sp, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val meta = listOf(p.ownerName, p.gender, p.voice.ifBlank { "Default" }, p.tone)
                                        .filter { it.isNotBlank() }.joinToString(" · ")
                                    Text(meta, fontSize = 12.sp, color = c.subtext, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                TextButton(onClick = { AiPersonaStore.save(ctx, p) }) { Text("Restore") }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun PersonaInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    style: TextStyle,
    singleLine: Boolean = false,
    minLines: Int = 1,
) {
    val c = LocalDialerColors.current
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        minLines = minLines,
        textStyle = style,
        cursorBrush = SolidColor(c.accent),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(Modifier.fillMaxWidth(), contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) {
                if (value.isEmpty()) {
                    Text(placeholder, style = style.copy(color = c.subtext), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        }
    )
}
