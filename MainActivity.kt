package com.openjarvis.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (granted[Manifest.permission.RECORD_AUDIO] == true) startWakeService()
            else Toast.makeText(this, "Microphone permission is needed for \"Hey Jarvis\"", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cfg = JarvisConfig.load(this)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 15f
            setPadding(0, pad, 0, 0)
            inner.addView(this)
        }

        fun field(hint: String, value: String, password: Boolean = false) = EditText(this).apply {
            this.hint = hint
            setText(value)
            setSingleLine()
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            inner.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        fun button(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { onClick() }
            inner.addView(this, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        label("Online server (your OpenJarvis)")
        val baseUrl = field("Server URL (e.g. http://192.168.0.10:8000)", cfg.baseUrl)
        val path = field("Chat path", cfg.path)
        val apiKey = field("API key (optional)", cfg.apiKey, password = true)
        val model = field("Model", cfg.model)

        label("Offline mode (server running on this phone)")
        val offline = SwitchCompat(this).apply {
            text = "Use offline server"
            isChecked = cfg.offline
            inner.addView(this)
        }
        val offlineUrl = field("On-device server URL", cfg.offlineUrl)
        val offlineModel = field("On-device model", cfg.offlineModel)

        label("ElevenLabs voice")
        val elevenKey = field("ElevenLabs API key", cfg.elevenKey, password = true)
        val voiceId = field("Voice ID", cfg.voiceId)
        val elevenModel = field("Voice model", cfg.elevenModel)

        fun save() = JarvisConfig.save(
            this,
            JarvisConfig(
                baseUrl = baseUrl.text.toString(),
                path = path.text.toString(),
                apiKey = apiKey.text.toString(),
                model = model.text.toString(),
                offline = offline.isChecked,
                offlineUrl = offlineUrl.text.toString(),
                offlineModel = offlineModel.text.toString(),
                elevenKey = elevenKey.text.toString(),
                voiceId = voiceId.text.toString(),
                elevenModel = elevenModel.text.toString(),
            ),
        )

        button("Save settings") {
            save()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        }
        button("Test voice") {
            save()
            Speaker.speak(this, "At your service, sir.")
        }
        button("1. Enable accessibility service") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        label("Commands")
        val command = field("Command, e.g. open WhatsApp", "")
        button("2. Run command") {
            val service = JarvisAccessibilityService.instance
            val text = command.text.toString().trim()
            when {
                service == null -> Toast.makeText(this, "Enable the Open Jarvis accessibility service first", Toast.LENGTH_LONG).show()
                text.isEmpty() -> Unit
                else -> { save(); service.runCommand(text) }
            }
        }
        button("Stop command") { JarvisAccessibilityService.instance?.stopCommand() }

        button("3. Start \"Hey Jarvis\" listening") {
            save()
            requestPermissionsThenListen()
        }
        button("Stop listening") {
            stopService(Intent(this, WakeWordService::class.java))
            Toast.makeText(this, "Stopped listening", Toast.LENGTH_SHORT).show()
        }

        logView = TextView(this).apply { textSize = 13f; setPadding(0, pad, 0, 0) }
        inner.addView(logView)

        logScroll = ScrollView(this).apply { addView(inner) }
        setContentView(logScroll)
    }

    private fun requestPermissionsThenListen() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isEmpty()) startWakeService() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun startWakeService() {
        if (JarvisAccessibilityService.instance == null) {
            Toast.makeText(this, "Tip: enable the accessibility service or commands won't run", Toast.LENGTH_LONG).show()
        }
        ContextCompat.startForegroundService(this, Intent(this, WakeWordService::class.java))
        Toast.makeText(this, "Say \"Hey Jarvis\"", Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        JarvisAccessibilityService.onLog = { line ->
            runOnUiThread {
                logView.append(line + "\n")
                logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
    }

    override fun onPause() {
        JarvisAccessibilityService.onLog = null
        super.onPause()
    }
}
