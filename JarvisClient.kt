package com.openjarvis.assistant

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** All settings, stored in SharedPreferences. */
data class JarvisConfig(
    // online server (your OpenJarvis server)
    val baseUrl: String,
    val path: String,
    val apiKey: String,
    val model: String,
    // offline mode: a server running on the phone itself (e.g. Termux + Ollama / llama.cpp)
    val offline: Boolean,
    val offlineUrl: String,
    val offlineModel: String,
    // ElevenLabs voice
    val elevenKey: String,
    val voiceId: String,
    val elevenModel: String,
) {
    companion object {
        private const val PREFS = "jarvis"

        fun load(ctx: Context): JarvisConfig {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            fun s(k: String, d: String) = p.getString(k, d) ?: d
            return JarvisConfig(
                baseUrl = s("base_url", "http://192.168.0.10:8000"),
                path = s("path", "/v1/chat/completions"),
                apiKey = s("api_key", ""),
                model = s("model", "qwen3:8b"),
                offline = p.getBoolean("offline", false),
                offlineUrl = s("offline_url", "http://127.0.0.1:11434"),
                offlineModel = s("offline_model", "qwen2.5:1.5b"),
                elevenKey = s("eleven_key", ""),
                voiceId = s("voice_id", ""),
                elevenModel = s("eleven_model", "eleven_flash_v2_5"),
            )
        }

        fun save(ctx: Context, c: JarvisConfig) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("base_url", c.baseUrl.trim())
                .putString("path", c.path.trim())
                .putString("api_key", c.apiKey.trim())
                .putString("model", c.model.trim())
                .putBoolean("offline", c.offline)
                .putString("offline_url", c.offlineUrl.trim())
                .putString("offline_model", c.offlineModel.trim())
                .putString("eleven_key", c.elevenKey.trim())
                .putString("voice_id", c.voiceId.trim())
                .putString("eleven_model", c.elevenModel.trim())
                .apply()
        }
    }
}

/**
 * Talks to a chat-completions style server (OpenAI format). In offline mode it uses the
 * on-device server instead of your online one; the path is shared by both.
 */
class JarvisClient(private val config: JarvisConfig) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS) // on-device models can be slow
        .build()

    /** Sends the conversation and returns the assistant's raw text reply. */
    fun chat(messages: JSONArray): String {
        val base = if (config.offline) config.offlineUrl else config.baseUrl
        val model = if (config.offline) config.offlineModel else config.model

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", 0)
            .toString()
            .toRequestBody("application/json".toMediaType())

        val url = base.trimEnd('/') + "/" + config.path.trimStart('/')
        val req = Request.Builder().url(url).post(body).apply {
            if (!config.offline && config.apiKey.isNotBlank()) header("Authorization", "Bearer ${config.apiKey}")
        }.build()

        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Server returned ${resp.code}: ${text.take(300)}")
            return JSONObject(text)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }
}
