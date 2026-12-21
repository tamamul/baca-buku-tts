package com.bacabuku.tts.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.bacabuku.tts.MainActivity
import com.bacabuku.tts.R
import com.bacabuku.tts.tts.TtsManager
import kotlinx.coroutines.*

/**
 * Foreground service so reading continues when screen is off / app in background.
 */
class TtsReaderService : Service() {

    private val binder = LocalBinder()
    private var ttsManager: TtsManager? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var pages: List<String> = emptyList()
    private var currentIndex = 0
    private var isPlaying = false
    private var speechRate = 1.0f
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var onProgress: ((Int, Int) -> Unit)? = null   // current page index, total
    var onStateChanged: ((Boolean) -> Unit)? = null // isPlaying
    var onFinished: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    inner class LocalBinder : Binder() {
        fun getService(): TtsReaderService = this@TtsReaderService
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        ttsManager = TtsManager(this)
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BacaBukuTTS::Reading")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> play()
            ACTION_PAUSE -> pause()
            ACTION_STOP -> stopReading()
            ACTION_NEXT -> nextPage()
            ACTION_PREV -> prevPage()
        }
        return START_STICKY
    }

    fun setContent(pages: List<String>, startIndex: Int = 0, rate: Float = 1.0f) {
        this.pages = pages.filter { it.isNotBlank() }
        this.currentIndex = startIndex.coerceIn(0, (this.pages.size - 1).coerceAtLeast(0))
        this.speechRate = rate
        ttsManager?.speechRate = rate
    }

    fun play() {
        if (pages.isEmpty()) return
        if (!isPlaying) {
            isPlaying = true
            onStateChanged?.invoke(true)
            startForeground(NOTIFICATION_ID, buildNotification())
            wakeLock?.acquire(60 * 60 * 1000L) // max 1 hour safety
            speakCurrent()
        }
    }

    fun pause() {
        isPlaying = false
        ttsManager?.stop()
        onStateChanged?.invoke(false)
        updateNotification()
        releaseWakeLock()
    }

    fun stopReading() {
        isPlaying = false
        ttsManager?.stop()
        onStateChanged?.invoke(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        releaseWakeLock()
        stopSelf()
    }

    fun nextPage() {
        if (currentIndex < pages.lastIndex) {
            currentIndex++
            if (isPlaying) speakCurrent() else onProgress?.invoke(currentIndex, pages.size)
        }
    }

    fun prevPage() {
        if (currentIndex > 0) {
            currentIndex--
            if (isPlaying) speakCurrent() else onProgress?.invoke(currentIndex, pages.size)
        }
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate
        ttsManager?.speechRate = rate
    }

    private fun speakCurrent() {
        if (!isPlaying || currentIndex !in pages.indices) {
            finishReading()
            return
        }
        onProgress?.invoke(currentIndex, pages.size)
        updateNotification()

        val text = pages[currentIndex]
        ttsManager?.speak(text, onDone = {
            if (isPlaying) {
                currentIndex++
                if (currentIndex < pages.size) {
                    scope.launch { speakCurrent() }
                } else {
                    finishReading()
                }
            }
        }, onError = {
            failReading(it)
        })
    }

    private fun failReading(message: String) {
        if (!isPlaying) return
        isPlaying = false
        onStateChanged?.invoke(false)
        onError?.invoke(message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        releaseWakeLock()
        stopSelf()
    }

    private fun finishReading() {
        isPlaying = false
        onStateChanged?.invoke(false)
        onFinished?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE)
        releaseWakeLock()
        stopSelf()
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseAction = if (isPlaying) {
            NotificationCompat.Action(
                android.R.drawable.ic_media_pause,
                getString(R.string.pause),
                pendingAction(ACTION_PAUSE)
            )
        } else {
            NotificationCompat.Action(
                android.R.drawable.ic_media_play,
                getString(R.string.play),
                pendingAction(ACTION_PLAY)
            )
        }

        val stopAction = NotificationCompat.Action(
            android.R.drawable.ic_menu_close_clear_cancel,
            getString(R.string.stop),
            pendingAction(ACTION_STOP)
        )

        val pageInfo = if (pages.isNotEmpty()) {
            "Hal ${currentIndex + 1} / ${pages.size}"
        } else ""

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText("$pageInfo • ${getString(R.string.notification_text)}")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pendingOpen)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(playPauseAction)
            .addAction(stopAction)
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText(pages.getOrNull(currentIndex)?.take(120) ?: ""))
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun pendingAction(action: String): PendingIntent {
        val intent = Intent(this, TtsReaderService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, action.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onDestroy() {
        scope.cancel()
        ttsManager?.shutdown()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "bacabuku_tts_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_PLAY = "com.bacabuku.tts.PLAY"
        const val ACTION_PAUSE = "com.bacabuku.tts.PAUSE"
        const val ACTION_STOP = "com.bacabuku.tts.STOP"
        const val ACTION_NEXT = "com.bacabuku.tts.NEXT"
        const val ACTION_PREV = "com.bacabuku.tts.PREV"
    }
}
