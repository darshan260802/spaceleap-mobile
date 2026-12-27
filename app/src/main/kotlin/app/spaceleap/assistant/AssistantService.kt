package app.spaceleap.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import app.spaceleap.assistant
import app.spaceleap.voice.Recognisers

/** Makes Spaceleap a choice under "Digital assistant app". */
class AssistantService : VoiceInteractionService()

class AssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = Session(this)

    /**
     * Holding Home, or whichever gesture the phone uses, ends up here. The pill belongs to the accessibility service, which can stay while
     * other apps are used, so this session only opens it and steps aside.
     */
    private class Session(context: Context) : VoiceInteractionSession(context) {
        override fun onPrepareShow(args: Bundle?, showFlags: Int) = setUiEnabled(false)

        override fun onShow(args: Bundle?, showFlags: Int) {
            context.assistant.summon()
            // Android first wants to hear that the session was shown.
            android.os.Handler(context.mainLooper).post(::hide)
        }
    }
}

/**
 * Android requires an assistant to bring a recogniser, and then uses it for every app that asks for the default one. Those requests are
 * passed on to the phone's real recogniser, so dictation elsewhere keeps working.
 */
class RecognitionForwarder : RecognitionService() {
    private var recogniser: SpeechRecognizer? = null

    override fun onStartListening(intent: Intent, callback: Callback) {
        recogniser?.destroy()
        val next = Recognisers.other(this)?.let { SpeechRecognizer.createSpeechRecognizer(this, it) } ?: return callback.error(SpeechRecognizer.ERROR_CLIENT)
        recogniser = next
        next.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = callback.readyForSpeech(params ?: Bundle())
            override fun onBeginningOfSpeech() = callback.beginningOfSpeech()
            override fun onRmsChanged(rmsdB: Float) = callback.rmsChanged(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) = callback.bufferReceived(buffer ?: ByteArray(0))
            override fun onEndOfSpeech() = callback.endOfSpeech()
            override fun onError(error: Int) = callback.error(error)
            override fun onResults(results: Bundle?) = callback.results(results ?: Bundle())
            override fun onPartialResults(partialResults: Bundle?) = callback.partialResults(partialResults ?: Bundle())
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        next.startListening(Intent(intent).setComponent(null))
    }

    override fun onStopListening(callback: Callback) { recogniser?.stopListening() }
    override fun onCancel(callback: Callback) { recogniser?.cancel() }
    override fun onDestroy() { recogniser?.destroy(); super.onDestroy() }
}
