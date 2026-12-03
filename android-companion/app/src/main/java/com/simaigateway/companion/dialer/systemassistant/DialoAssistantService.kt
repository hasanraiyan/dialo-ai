package com.simaigateway.companion.dialer.systemassistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.simaigateway.companion.dialer.AiPower
import com.simaigateway.companion.dialer.AiStore
import com.simaigateway.companion.dialer.DialerPrefs

/**
 * Native Android [VoiceInteractionService] backing Dialo's `ROLE_ASSISTANT` integration.
 *
 * Normal system assistant invocation routes to [DialoSessionService] -> [DialoAssistantSession]
 * without launching [com.simaigateway.companion.dialer.DialerActivity].
 * No local wake word or always-listening microphone capture is performed.
 */
class DialoAssistantService : VoiceInteractionService() {

    override fun onReady() {
        super.onReady()
        DialerPrefs.init(this)
        AiStore.init(this)
        SystemAssistantSettings.init(this)
        AssistantRoleManager.onServiceConnected(this)
        // Do not request screenshots or view-hierarchy scraping of the underlying app.
        disabledShowContext =
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        super.onLaunchVoiceAssistFromKeyguard()
        val args = Bundle().apply {
            putBoolean(EXTRA_FROM_KEYGUARD, true)
        }
        showSession(args, 0)
    }

    override fun onPrepareToShowSession(args: Bundle, flags: Int) {
        super.onPrepareToShowSession(args, flags)
        AiPower.init(this)
        SystemAssistantSettings.init(this)
    }

    override fun onShutdown() {
        ActiveAssistantSessionRegistry.dismissAll("Dialo assistant session ended.")
        AssistantRoleManager.onServiceDisconnected(this)
        super.onShutdown()
    }

    companion object {
        const val EXTRA_FROM_KEYGUARD = "com.simaigateway.companion.extra.FROM_KEYGUARD"
    }
}

/**
 * Minimal [RecognitionService] referenced by `dialo_voice_interaction_service.xml` so Android's
 * `VoiceInteractionServiceInfo` parser accepts Dialo across all API levels (26–34) and OEMs.
 *
 * Dialo's live voice experience uses [com.simaigateway.companion.dialer.DialoVoiceSession] inside
 * the explicit assistant overlay; no passive or background speech recognition is run here.
 */
class DialoRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        runCatching { listener?.error(SpeechRecognizer.ERROR_CLIENT) }
    }

    override fun onCancel(listener: Callback?) = Unit

    override fun onStopListening(listener: Callback?) = Unit
}
