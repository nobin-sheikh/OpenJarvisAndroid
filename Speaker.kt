package com.openjarvis.assistant

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Speaks Jarvis's replies. Uses ElevenLabs when online and a key + voice ID are set;
 * otherwise (offline mode, no key, no network, API error) falls back to Android's built-in TTS.
 */
object Speaker {

    @Volatile var isSpeaking = false

    private val main = Handler(Looper.getMainLooper())
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null

    fun speak(ctx: Context, text: String) {
        val app = ctx.applicationContext
        if (text.isBlank()) return
        isSpeaking = true
        thread(name = "jarvis-speak") {
            val cfg = JarvisConfig.load(app)
            val useEleven = !cfg.offline && cfg.elevenKey.isNotBlank() && cfg.voiceId.isNotBlank()
            val file = if (useEleven) fetchElevenLabs(app, cfg, text) else null
            main.post {
                if (file != null) play(app, file, text) else speakWithAndroid(app, text)
            }
        }
    }

    fun stop() {
        main.post {
            player?.release(); player = null
            tts?.stop()
            isSpeaking = false
        }
    }

    // ---- ElevenLabs ------------------------------------------------------------------------

    /** Downloads the spoken mp3 into the cache. Returns null on any failure. */
    private fun fetchElevenLabs(app: Context, cfg: JarvisConfig, text: String): File? = try {
        val url = "https://api.elevenlabs.io".toHttpUrl().newBuilder()
            .addPathSegments("v1/text-to-speech")
            .addPathSegment(cfg.voiceId)
            .addQueryParameter("output_format", "mp3_44100_128")
            .build()
        val body = JSONObject()
            .put("text", text)
            .put("model_id", cfg.elevenModel)
            .toString()
            .toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url(url)
            .header("xi-api-key", cfg.elevenKey)
            .header("Accept", "audio/mpeg")
            .post(body)
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                JarvisAccessibilityService.onLog?.invoke("ElevenLabs error ${resp.code}; using phone voice.")
                null
            } else {
                File(app.cacheDir, "jarvis_tts.mp3").also { it.writeBytes(resp.body!!.bytes()) }
            }
        }
    } catch (e: Exception) {
        JarvisAccessibilityService.onLog?.invoke("ElevenLabs unreachable; using phone voice.")
        null
    }

    private fun play(app: Context, file: File, text: String) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener { it.release(); player = null; isSpeaking = false }
                setOnErrorListener { mp, _, _ ->
                    mp.release(); player = null
                    speakWithAndroid(app, text)
                    true
                }
                prepare()
                start()
            }
        } catch (e: Exception) {
            speakWithAndroid(app, text)
        }
    }

    // ---- Android built-in TTS (works offline) ------------------------------------------------

    private fun speakWithAndroid(app: Context, text: String) {
        fun say(t: TextToSpeech) {
            t.language = Locale.getDefault()
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { isSpeaking = false }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { isSpeaking = false }
            })
            t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis")
        }

        val existing = tts
        if (existing != null && ttsReady) {
            say(existing)
        } else {
            var created: TextToSpeech? = null
            created = TextToSpeech(app) { status ->
                if (status == TextToSpeech.SUCCESS && created != null) {
                    ttsReady = true
                    say(created!!)
                } else {
                    isSpeaking = false
                }
            }
            tts = created
        }
    }
}
