package app.spaceleap.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Finds a real speech recogniser. Being the default assistant makes Spaceleap the phone's default recogniser as well, so asking
 * Android for "the" recogniser would lead straight back here. It is always chosen by name.
 */
object Recognisers {
    private val preferred = listOf("com.google.android.googlequicksearchbox", "com.google.android.tts", "com.google.android.as")

    fun other(context: Context): ComponentName? = context.packageManager
        .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), PackageManager.ResolveInfoFlags.of(0)).map { it.serviceInfo }
        .filter { it.packageName != context.packageName }
        .minByOrNull { service -> preferred.indexOf(service.packageName).let { if (it < 0) preferred.size else it } }
        ?.let { ComponentName(it.packageName, it.name) }

    @Suppress("DEPRECATION")
    fun create(context: Context, isOnDevice: Boolean): SpeechRecognizer? =
        if (isOnDevice) runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() else other(context)?.let { SpeechRecognizer.createSpeechRecognizer(context, it) }

    fun hasOnDevice(context: Context) = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /**
     * Recognises a phrase that Spaceleap's own microphone hears. `ended` is called once, with what was said and the error, if any. Null when this
     * phone has no such recogniser. Whoever starts it destroys it to stop early.
     */
    fun hear(context: Context, phrase: Phrase, isOnDevice: Boolean, language: String, names: List<String>, partial: (String) -> Unit, ended: (text: String, error: Int?) -> Unit): SpeechRecognizer? {
        val recogniser = create(context, isOnDevice) ?: run { phrase.sound.close(); return null }
        var words = ""
        fun end(text: String, error: Int?) { recogniser.destroy(); runCatching { phrase.sound.close() }; ended(text, error) }
        recogniser.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(results: Bundle?) { results.text().takeIf(String::isNotBlank)?.let { words = it; partial(it) } }
            // Some recognisers leave the final result empty when the last partial one was already right.
            override fun onResults(results: Bundle?) = end(results.text().ifBlank { words }, null)
            // What was heard so far still counts when the recogniser gives up on the ending.
            override fun onError(error: Int) = end(words, error.takeIf { it != SpeechRecognizer.ERROR_NO_MATCH && it != SpeechRecognizer.ERROR_SPEECH_TIMEOUT })
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recogniser.startListening(request(context, language, names).apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, phrase.sound)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, PhraseMicrophone.RATE)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        })
        return recogniser
    }

    fun request(context: Context, language: String, names: List<String>) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names.take(100)))
    }
}
