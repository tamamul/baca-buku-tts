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

    private data class SpeechRequest(
        val text: String,
        val queueMode: Int,
        val onDone: (() -> Unit)?,
        val onError: ((String) -> Unit)?
    )

    private var tts: TextToSpeech? = null
    private val ready = AtomicBoolean(false)
    private val initializationLock = Any()
    private var initializationError: String? = null
    private var pendingSpeech: SpeechRequest? = null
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
                val pending = synchronized(initializationLock) {
                    ready.set(true)
                    pendingSpeech.also { pendingSpeech = null }
                }
                Log.d(TAG, "TTS ready")
                pending?.let(::speakNow)
            } else {
                val message = "TTS gagal diinisialisasi (kode $status)"
                val pending = synchronized(initializationLock) {
                    initializationError = message
                    pendingSpeech.also { pendingSpeech = null }
                }
                Log.e(TAG, message)
                pending?.onError?.invoke(message)
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                val callback = onUtteranceDone
                onUtteranceDone = null
                onError = null
                callback?.invoke()
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                reportUtteranceError("Error saat berbicara")
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                reportUtteranceError("Error TTS code $errorCode")
            }
        })
    }

    fun isReady(): Boolean = ready.get() && tts != null

    fun speak(text: String, onDone: (() -> Unit)? = null, onError: ((String) -> Unit)? = null) {
        submitSpeech(text, TextToSpeech.QUEUE_FLUSH, onDone, onError)
    }

    fun speakQueue(text: String, onDone: (() -> Unit)? = null) {
        submitSpeech(text, TextToSpeech.QUEUE_ADD, onDone, null)
    }

    private fun submitSpeech(
        text: String,
        queueMode: Int,
        onDone: (() -> Unit)?,
        onError: ((String) -> Unit)?
    ) {
        val speechText = normalizeForSpeech(text)
        if (!isReady() || speechText.isBlank()) {
            if (speechText.isBlank()) {
                onDone?.invoke()
                return
            }
            val request = SpeechRequest(speechText, queueMode, onDone, onError)
            var startImmediately = false
            var failure: String? = null
            synchronized(initializationLock) {
                when {
                    ready.get() -> startImmediately = true
                    initializationError != null -> failure = initializationError
                    else -> pendingSpeech = request
                }
            }
            if (startImmediately) speakNow(request)
            else failure?.let { onError?.invoke(it) }
            return
        }
        speakNow(SpeechRequest(speechText, queueMode, onDone, onError))
    }

    private fun speakNow(request: SpeechRequest) {
        onUtteranceDone = request.onDone
        onError = request.onError
        val id = UUID.randomUUID().toString()
        val result = tts?.speak(request.text, request.queueMode, null, id)
            ?: TextToSpeech.ERROR
        if (result == TextToSpeech.ERROR) {
            reportUtteranceError("TTS gagal memulai pembacaan")
        }
    }

    private fun reportUtteranceError(message: String) {
        val callback = onError
        onUtteranceDone = null
        onError = null
        callback?.invoke(message)
    }

    private fun normalizeForSpeech(text: String): String =
        text.replace(LINE_BREAKS, " ").trim()

    fun stop() {
        synchronized(initializationLock) {
            pendingSpeech = null
        }
        onUtteranceDone = null
        onError = null
        tts?.stop()
    }

    fun shutdown() {
        synchronized(initializationLock) {
            pendingSpeech = null
        }
        onUtteranceDone = null
        onError = null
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
