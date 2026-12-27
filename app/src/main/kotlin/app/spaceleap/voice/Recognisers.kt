package app.spaceleap.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.RecognitionService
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
}
