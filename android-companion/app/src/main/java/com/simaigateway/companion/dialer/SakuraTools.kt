package com.simaigateway.companion.dialer

internal enum class SakuraReaction(val id: String, val duration: Double) {
    BLINK("blink", 145.0), NOD("nod", 700.0), TILT("tilt", 500.0),
    BOW("bow", 1_500.0), WAVE("wave", 1_900.0), THUMBS_UP("thumbs_up", 2_000.0), THINK("think", 2_600.0)
}

internal object SakuraTools {
    const val EMOTION = "set_avatar_emotion"
    const val REACTION = "trigger_avatar_reaction"

    val definitions = listOf(
        ToolDef(EMOTION, "Change Sakura's facial expression. Use sparingly and keep it appropriate to the conversation.",
            listOf(ToolParam("emotion", "string", "Choose an available expression.", SakuraEmotion.entries.map { it.id }))),
        ToolDef(REACTION, "Play a quick gesture on Sakura. Use sparingly.",
            listOf(ToolParam("reaction", "string", "Choose an available reaction.", SakuraReaction.entries.map { it.id })))
    )

    private val avatarTag = Regex(
        "(?is)</?(?:set_avatar_emotion|trigger_avatar_reaction|speaker:audio_emotion)\\b[^>]*(?:>|$)"
    )

    private val emotionAnnotation = Regex("(?is)<speaker:audio_emotion\\b[^>]*>.*?</speaker:audio_emotion>")

    fun cleanCaption(text: String) = avatarTag.replace(emotionAnnotation.replace(text, ""), "").trim()
}
