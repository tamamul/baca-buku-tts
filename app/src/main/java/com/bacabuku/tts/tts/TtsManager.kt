package com.bacabuku.tts.tts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin wrapper around Android built-in TextToSpeech.
 * Keeps the APK small — no neural model bundled.
 */
class TtsManager(context: Context) {

    private var tts: TextToSpeech? = null
    private val ready = AtomicBoolean(false)
    private var onUtteranceDone: (() -> Unit)? = null
    private var onError: ((String) -> Unit)? = null

    var speechRate: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.5f, 2.5f)
            tts?.setSpeechRate(field)
        }

    var pitch: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.5f, 2.0f)
            tts?.setPitch(field)
        }

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                // Prefer Indonesian, then English, then default
                val resultId = tts?.setLanguage(Locale("id", "ID"))
                if (resultId == TextToSpeech.LANG_MISSING_DATA || resultId == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.setLanguage(Locale.getDefault())
                }
                tts?.setSpeechRate(speechRate)
                tts?.setPitch(pitch)
                ready.set(true)
                Log.d(TAG, "TTS ready")
            } else {
                Log.e(TAG, "TTS init failed: $status")
                onError?.invoke("TTS gagal diinisialisasi")
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                onUtteranceDone?.invoke()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onError?.invoke("Error saat berbicara")
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                onError?.invoke("Error TTS code $errorCode")
            }
        })
    }

    fun isReady(): Boolean = ready.get() && tts != null

    fun speak(text: String, onDone: (() -> Unit)? = null, onError: ((String) -> Unit)? = null) {
        val speechText = normalizeForSpeech(text)
        if (!isReady() || speechText.isBlank()) {
            onDone?.invoke()
            return
        }
        this.onUtteranceDone = onDone
        this.onError = onError
        val id = UUID.randomUUID().toString()
        tts?.speak(speechText, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    fun speakQueue(text: String, onDone: (() -> Unit)? = null) {
        val speechText = normalizeForSpeech(text)
        if (!isReady() || speechText.isBlank()) {
            onDone?.invoke()
            return
        }
        this.onUtteranceDone = onDone
        val id = UUID.randomUUID().toString()
        tts?.speak(speechText, TextToSpeech.QUEUE_ADD, null, id)
    }

    private fun normalizeForSpeech(text: String): String =
        text.replace(LINE_BREAKS, " ").trim()

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready.set(false)
    }

    companion object {
        private const val TAG = "TtsManager"
        private val LINE_BREAKS = Regex("\\s*\\R\\s*")
    }
}
