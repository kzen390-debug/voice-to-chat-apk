package com.voicetochat.app

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class ChatAutoSendAccessibilityService : AccessibilityService() {

    companion object {
        const val PKG_CHATGPT = "com.openai.chatgpt"
        const val PKG_GEMINI_BARD = "com.google.android.apps.bard"
        const val PKG_GOOGLE_APP = "com.google.android.googlequicksearchbox"

        @Volatile
        var instance: ChatAutoSendAccessibilityService? = null
            private set

        @Volatile
        var replyChunkListener: ((text: String, isFirst: Boolean) -> Unit)? = null

        @Volatile
        var replyCompleteListener: ((fullReply: String, sourcePkg: String) -> Unit)? = null

        @Volatile
        var statusListener: ((statusText: String) -> Unit)? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isMonitoringReply = false
    private var lastSentPrompt = ""
    private var activeSourcePkg = ""
    private var detectedGeminiPkg = PKG_GEMINI_BARD
    private var baselineTexts = mutableSetOf<String>()
    private var latestCandidate = ""
    private var spokenLength = 0
    private var hasStartedSpeaking = false
    private var monitorStartedAt = 0L

    private var pendingRelayText: String? = null
    private var pendingRelayTargetPkg: String? = null
    private var relayAttempts = 0

    private val ignoredLabels = setOf(
        "chatgpt", "gemini", "new chat", "temporary chat", "message chatgpt",
        "ask gemini", "ask anything", "send", "stop", "stop generating", "copy",
        "regenerate", "good response", "bad response", "read aloud",
        "voice", "attach", "search", "reason", "today", "yesterday",
        "gemini can make mistakes, so double-check it",
        "chatgpt can make mistakes. check important info."
    )

    private val replyStableRunnable = Runnable {
        if (!isMonitoringReply) return@Runnable
        val full = latestCandidate.trim()
        val pkg = activeSourcePkg
        isMonitoringReply = false
        if (full.isNotEmpty() && !baselineTexts.contains(full)) {
            baselineTexts.add(full)
            val start = spokenLength.coerceAtMost(full.length)
            val remainder = full.substring(start).trim()
            val shouldSpeak = if (Prefs.isBridgeMode(this)) Prefs.isBridgeSpeak(this) else Prefs.isReadReplies(this)
            if (shouldSpeak && remainder.isNotEmpty()) {
                replyChunkListener?.invoke(remainder, !hasStartedSpeaking)
                hasStartedSpeaking = true
            }
        }
        latestCandidate = ""
        spokenLength = 0
        hasStartedSpeaking = false
        replyCompleteListener?.invoke(full, pkg)
    }

    private val relayRetryRunnable = object : Runnable {
        override fun run() {
            val text = pendingRelayText ?: return
            val targetPkg = pendingRelayTargetPkg ?: return
            val root = rootInActiveWindow
            val currentPkg = root?.packageName?.toString().orEmpty()

            if (root != null && isMatchingTarget(currentPkg, targetPkg)) {
                val inputNode = findEditableNode(root)
                if (inputNode != null) {
                    pendingRelayText = null
                    pendingRelayTargetPkg = null
                    relayAttempts = 0
                    insertTextAndSend(text, true)
                    return
                }
            }

            relayAttempts++
            if (relayAttempts < 24) {
                mainHandler.postDelayed(this, 250L)
            } else {
                pendingRelayText = null
                pendingRelayTargetPkg = null
                relayAttempts = 0
                statusListener?.invoke("Could not find chat box in target app")
            }
        }
    }

    private fun isMatchingTarget(currentPkg: String, targetPkg: String): Boolean {
        if (currentPkg == targetPkg) return true
        if (targetPkg == PKG_GEMINI_BARD && currentPkg == PKG_GOOGLE_APP) return true
        if (targetPkg == PKG_GOOGLE_APP && currentPkg == PKG_GEMINI_BARD) return true
        return false
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg == packageName) return

        if (pkg == PKG_GEMINI_BARD || pkg == PKG_GOOGLE_APP) {
            detectedGeminiPkg = pkg
        }

        if (!isMonitoringReply) return
        val shouldMonitor = Prefs.isReadReplies(this) || Prefs.isBridgeMode(this)
        if (!shouldMonitor) return

        if (System.currentTimeMillis() - monitorStartedAt > 45_000L) {
            stopReplyMonitoring()
            replyCompleteListener?.invoke("", pkg)
            return
        }

        val visibleTexts = mutableListOf<String>()
        collectReadableTexts(root, visibleTexts)

        val newTexts = visibleTexts.filter { txt ->
            val norm = txt.trim()
            norm.length >= 6 &&
                !baselineTexts.contains(norm) &&
                norm != lastSentPrompt &&
                !norm.equals(lastSentPrompt, ignoreCase = true) &&
                !ignoredLabels.contains(norm.lowercase())
        }

        val candidate = newTexts.joinToString("\n").trim()
        if (candidate.isNotEmpty() && candidate != latestCandidate) {
            latestCandidate = candidate
            activeSourcePkg = pkg

            val shouldSpeak = if (Prefs.isBridgeMode(this)) Prefs.isBridgeSpeak(this) else Prefs.isReadReplies(this)
            if (shouldSpeak && candidate.length > spokenLength) {
                val unspoken = candidate.substring(spokenLength)
                val boundary = findLastSentenceBoundary(unspoken)
                if (boundary > 0) {
                    val chunk = unspoken.substring(0, boundary).trim()
                    if (chunk.length >= 4) {
                        spokenLength += boundary
                        replyChunkListener?.invoke(chunk, !hasStartedSpeaking)
                        hasStartedSpeaking = true
                    }
                }
            }

            mainHandler.removeCallbacks(replyStableRunnable)
            mainHandler.postDelayed(replyStableRunnable, 600L)
        }
    }

    private fun findLastSentenceBoundary(text: String): Int {
        var best = -1
        val delimiters = listOf(". ", "! ", "? ", "\n")
        for (d in delimiters) {
            val idx = text.lastIndexOf(d)
            if (idx != -1) {
                val end = idx + d.length
                if (end > best) best = end
            }
        }
        return best
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        stopReplyMonitoring()
        instance = null
    }

    fun stopReplyMonitoring() {
        isMonitoringReply = false
        latestCandidate = ""
        spokenLength = 0
        hasStartedSpeaking = false
        pendingRelayText = null
        pendingRelayTargetPkg = null
        mainHandler.removeCallbacks(replyStableRunnable)
        mainHandler.removeCallbacks(relayRetryRunnable)
    }

    fun relayToOtherApp(replyText: String, fromPkg: String): Boolean {
        val targetPkg = if (fromPkg == PKG_CHATGPT) {
            detectedGeminiPkg
        } else {
            PKG_CHATGPT
        }

        val launchIntent = packageManager.getLaunchIntentForPackage(targetPkg)
            ?: if (targetPkg == PKG_GEMINI_BARD) {
                packageManager.getLaunchIntentForPackage(PKG_GOOGLE_APP)
            } else {
                null
            }
            ?: return false

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        pendingRelayText = replyText
        pendingRelayTargetPkg = targetPkg
        relayAttempts = 0

        val label = if (targetPkg == PKG_CHATGPT) "ChatGPT" else "Gemini"
        statusListener?.invoke("Relaying to $label...")

        startActivity(launchIntent)
        mainHandler.removeCallbacks(relayRetryRunnable)
        mainHandler.postDelayed(relayRetryRunnable, 450L)
        return true
    }

    fun insertTextAndSend(text: String, autoSend: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val inputNode = findEditableNode(root) ?: return false
        val pkg = root.packageName?.toString().orEmpty()
        activeSourcePkg = pkg

        if (Prefs.isReadReplies(this) || Prefs.isBridgeMode(this)) {
            val snapshot = mutableListOf<String>()
            collectReadableTexts(root, snapshot)
            baselineTexts.clear()
            baselineTexts.addAll(snapshot.map { it.trim() })
            baselineTexts.add(text.trim())
            lastSentPrompt = text.trim()
            latestCandidate = ""
            spokenLength = 0
            hasStartedSpeaking = false
            monitorStartedAt = System.currentTimeMillis()
        }

        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        val existing = inputNode.text?.toString()?.trim().orEmpty()
        val combined = if (existing.isEmpty()) text else "$existing $text"

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
        }
        val setSuccess = inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (!setSuccess) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("VoiceToChat", combined))
            inputNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }

        if (autoSend) {
            mainHandler.postDelayed({
                val freshRoot = rootInActiveWindow ?: return@postDelayed
                val sendBtn = findSendButton(freshRoot)
                if (sendBtn != null) {
                    sendBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    inputNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                if (Prefs.isReadReplies(this) || Prefs.isBridgeMode(this)) {
                    isMonitoringReply = true
                }
            }, 60L)
        }

        return true
    }

    private fun collectReadableTexts(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (node == null || !node.isVisibleToUser) return
        if (!node.isEditable) {
            val cls = node.className?.toString().orEmpty()
            if (!cls.contains("Button", ignoreCase = true) &&
                !cls.contains("EditText", ignoreCase = true)
            ) {
                val txt = node.text?.toString()?.trim()
                if (!txt.isNullOrEmpty() && !out.contains(txt)) {
                    out.add(txt)
                }
            }
        }
        for (i in 0 until node.childCount) {
            collectReadableTexts(node.getChild(i), out)
        }
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) {
            return focused
        }
        return traverseForEditable(root)
    }

    private fun traverseForEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isVisibleToUser) {
            return node
        }
        for (i in 0 until node.childCount) {
            val found = traverseForEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findSendButton(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isClickable && node.isEnabled && node.isVisibleToUser) {
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()

            val matchesLabel = desc == "send" || desc.contains("send message") ||
                desc.contains("send prompt") || text == "send" ||
                desc == "submit" || text == "submit"
            val matchesId = viewId.endsWith("send") || viewId.contains("send_btn") ||
                viewId.contains("send_button") || viewId.contains("btn_send") ||
                viewId.contains("ib_send")

            if (matchesLabel || matchesId) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findSendButton(node.getChild(i))
            if (found != null) return found
        }
        return null
    }
}
