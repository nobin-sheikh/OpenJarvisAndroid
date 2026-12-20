package com.openjarvis.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Agent loop: read the screen -> ask the Jarvis server what to do -> perform one action -> repeat.
 * The model only ever picks from the fixed action list below; anything else is ignored.
 */
class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
        @Volatile var onLog: ((String) -> Unit)? = null

        private const val MAX_STEPS = 8
        private const val MAX_SCREEN_ITEMS = 80

        private val SYSTEM_PROMPT = """
            You are Jarvis, an assistant that controls an Android phone through an accessibility service.
            Each turn you receive the user's command and the current screen contents.
            Reply with ONE JSON object and nothing else. Allowed actions:
              {"action":"open_app","name":"<app name>"}
              {"action":"click","text":"<visible text or description of the element>"}
              {"action":"type","text":"<text to enter in the focused or first input field>"}
              {"action":"scroll","direction":"down"|"up"}
              {"action":"back"}
              {"action":"home"}
              {"action":"wait"}
              {"action":"say","text":"<reply to the user>"}
              {"action":"done","text":"<short summary of what was done>"}
            Screen lines look like: [clickable] Label, [input] Hint, or plain text.
            Take one step at a time. When the command is complete, or if it is only a question, use "done" or "say".
            Never make purchases, send money or delete data unless the user's command explicitly says so.
        """.trimIndent()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override fun onServiceConnected() {
        instance = this
        log("Accessibility service connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { stopCommand() }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        super.onDestroy()
    }

    private fun log(msg: String) { onLog?.invoke(msg) }

    fun stopCommand() {
        job?.cancel()
        Speaker.stop()
        log("Stopped.")
    }

    fun runCommand(command: String) {
        job?.cancel()
        job = scope.launch {
            val client = JarvisClient(JarvisConfig.load(this@JarvisAccessibilityService))
            val messages = JSONArray().put(msg("system", SYSTEM_PROMPT))
            log("> $command")

            try {
                for (step in 1..MAX_STEPS) {
                    if (!isActive) return@launch
                    val screen = readScreen()
                    messages.put(msg("user", "Command: $command\n\nCurrent screen:\n$screen"))

                    val reply = client.chat(messages)
                    messages.put(msg("assistant", reply))

                    val action = parseAction(reply)
                    if (action == null) {
                        log("Could not understand the reply: ${reply.take(120)}")
                        return@launch
                    }
                    val type = action.optString("action")
                    log("[$step] $type ${action.optString("name")}${action.optString("text")}${action.optString("direction")}")

                    when (type) {
                        "say", "done" -> {
                            val reply = action.optString("text")
                            log("Jarvis: $reply")
                            Speaker.speak(this@JarvisAccessibilityService, reply)
                            return@launch
                        }
                        else -> {
                            val ok = perform(action)
                            if (!ok) log("   (action failed)")
                            delay(1200) // let the UI settle
                        }
                    }
                }
                log("Stopped after $MAX_STEPS steps.")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                log("Error: ${e.message}")
            }
        }
    }

    // ---- actions -------------------------------------------------------------------------

    private fun perform(a: JSONObject): Boolean = when (a.optString("action")) {
        "open_app" -> openApp(a.optString("name"))
        "click" -> clickText(a.optString("text"))
        "type" -> typeText(a.optString("text"))
        "scroll" -> scroll(a.optString("direction", "down"))
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "wait" -> true
        else -> false
    }

    private fun openApp(name: String): Boolean {
        if (name.isBlank()) return false
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val match = pm.queryIntentActivities(launcher, 0).firstOrNull {
            it.loadLabel(pm).toString().contains(name, ignoreCase = true)
        } ?: return false
        val intent = pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return true
    }

    private fun clickText(text: String): Boolean {
        if (text.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val candidates = root.findAccessibilityNodeInfosByText(text).ifEmpty {
            // fall back to content descriptions
            collect(root).filter { it.contentDescription?.contains(text, true) == true }
        }
        for (node in candidates) {
            var n: AccessibilityNodeInfo? = node
            while (n != null) {
                if (n.isClickable && n.isEnabled) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                n = n.parent
            }
        }
        return false
    }

    private fun typeText(text: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: collect(root).firstOrNull { it.isEditable }
            ?: return false
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun scroll(direction: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = collect(root).firstOrNull { it.isScrollable } ?: return false
        val act = if (direction == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        return node.performAction(act)
    }

    // ---- screen reading ------------------------------------------------------------------

    private fun readScreen(): String {
        val root = rootInActiveWindow ?: return "(screen not readable)"
        val lines = LinkedHashSet<String>()
        for (n in collect(root)) {
            val label = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
            val tag = when {
                n.isEditable -> "[input] "
                n.isClickable -> "[clickable] "
                else -> ""
            }
            if (label.isNotEmpty() || n.isEditable) lines.add(tag + label.take(80))
            if (lines.size >= MAX_SCREEN_ITEMS) break
        }
        return "App: ${root.packageName}\n" + lines.joinToString("\n")
    }

    private fun collect(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            out.add(n)
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return out
    }

    // ---- helpers -------------------------------------------------------------------------

    private fun msg(role: String, content: String) =
        JSONObject().put("role", role).put("content", content)

    /** Pulls the first JSON object out of the model's reply (models sometimes add prose or code fences). */
    private fun parseAction(reply: String): JSONObject? {
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try { JSONObject(reply.substring(start, end + 1)) } catch (_: Exception) { null }
    }
}
