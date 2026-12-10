package io.github.first_uninteresting_username.purple.assistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** The default-assistant entry (ROLE_ASSISTANT); the system binds it while Purple holds the role. */
class PurpleInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        instance = this
    }

    override fun onShutdown() {
        if (instance === this) instance = null
        super.onShutdown()
    }

    companion object {
        /** The bound service while Purple is the default assistant (used to bring the sheet back). */
        @Volatile var instance: PurpleInteractionService? = null
            private set
    }
}

/** Creates the window shown on the assistant gesture / long-press power. */
class PurpleSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = PurpleSession(this)
}

/**
 * The platform requires a recognitionService in the voice-interaction metadata. Purple does no
 * standalone speech-to-text (Gemini Live hears audio directly), so this always reports an error.
 */
class StubRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        listener.error(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
