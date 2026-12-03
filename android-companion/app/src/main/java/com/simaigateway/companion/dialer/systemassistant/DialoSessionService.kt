package com.simaigateway.companion.dialer.systemassistant

import android.os.Bundle
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

/**
 * Factory service that creates [DialoAssistantSession] instances when the system invokes the
 * default digital assistant.
 */
class DialoSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = DialoAssistantSession(this)
}
