package com.openjarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat

/**
 * Listens in the background for "Hey Jarvis" using Android's built-in SpeechRecognizer.
 *
 *  - "Hey Jarvis open WhatsApp"  -> runs "open WhatsApp" right away
 *  - "Hey Jarvis" (pause)        -> notification changes to "Listening...", next phrase is the command
 */
class WakeWordService : Service() {

    companion object {
        const val CHANNEL_ID = "jarvis_listening"
        const val NOTIF_ID = 1
        @Volatile var running = false

        private val WAKE = Regex("""(?:hey|hi|okay|ok)?\s*jarvis[,.!?]?\s*(.*)""", RegexOption.IGNORE_CASE)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var awaitingCommand = false
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildNotification("Say \"Hey Jarvis\""))
        running = true
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            JarvisAccessibilityService.onLog?.invoke("Speech recognition is not available on this device.")
            stopSelf()
            return
        }
        listen()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        stopped = true
        running = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    // ---- recognition loop (must run on the main thread) -----------------------------------

    private fun listen() {
        if (stopped) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(listener)
            startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                    // In offline mode, use the on-device speech model (download it in the phone's
                    // Google/Speech settings first).
                    if (JarvisConfig.load(this@WakeWordService).offline) {
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    }
                }
            )
        }
    }

    private fun relisten(delayMs: Long = 400) {
        // Don't listen while Jarvis is talking, or it will hear itself.
        main.postDelayed({ if (Speaker.isSpeaking) relisten(600) else listen() }, delayMs)
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
            handle(heard)
            relisten()
        }

        override fun onError(error: Int) {
            // No match / timeout are normal when nobody is talking; just keep listening.
            if (awaitingCommand && error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) setAwaiting(false)
            val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1500L else 400L
            relisten(delay)
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handle(heard: String) {
        if (heard.isEmpty() || Speaker.isSpeaking) return

        if (awaitingCommand) {
            setAwaiting(false)
            dispatch(heard)
            return
        }

        val match = WAKE.find(heard) ?: return
        if (!heard.contains("jarvis", ignoreCase = true)) return
        val command = match.groupValues[1].trim()
        if (command.isNotEmpty()) dispatch(command) else setAwaiting(true)
    }

    private fun dispatch(command: String) {
        val service = JarvisAccessibilityService.instance
        if (service == null) {
            JarvisAccessibilityService.onLog?.invoke("Heard \"$command\" but the accessibility service is off.")
            return
        }
        service.runCommand(command)
    }

    private fun setAwaiting(value: Boolean) {
        awaitingCommand = value
        val text = if (value) "Listening... what should I do?" else "Say \"Hey Jarvis\""
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    // ---- notification ----------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Jarvis listening", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Open Jarvis")
            .setContentText(text)
            .setOngoing(true)
            .build()

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }
}
