package com.voicetochat.app

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class ChatAutoSendAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ChatAutoSendAccessibilityService? = null
            private set

        @Volatile
        var replyListener: ((String) -> Unit)? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var isMonitoringReply = false
    private var lastSentPrompt = ""
    private var baselineTexts = mutableSetOf<String>()
    private var latestCandidate = ""
    private var monitorStartedAt = 0L

    private val ignoredLabels = setOf(
        "chatgpt", "new chat", "temporary chat", "message chatgpt",
        "ask anything", "send", "stop", "stop generating", "copy",
        "regenerate", "good response", "bad response", "read aloud",
        "voice", "attach", "search", "reason", "today", "yesterday"
    )

    private val replyStableRunnable = Runnable {
        if (!isMonitoringReply) return@Runnable
        val reply = latestCandidate.trim()
        if (reply.isNotEmpty() && !baselineTexts.contains(reply)) {
            baselineTexts.add(reply)
            isMonitoringReply = false
            latestCandidate = ""
            replyListener?.invoke(reply)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isMonitoringReply || !Prefs.isReadReplies(this)) return
        if (System.currentTimeMillis() - monitorStartedAt > 45_000L) {
            isMonitoringReply = false
            mainHandler.removeCallbacks(replyStableRunnable)
            return
        }

        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() == packageName) return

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
            mainHandler.removeCallbacks(replyStableRunnable)
            mainHandler.postDelayed(replyStableRunnable, 1500L)
        }
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(replyStableRunnable)
        instance = null
    }

    fun stopReplyMonitoring() {
        isMonitoringReply = false
        latestCandidate = ""
        mainHandler.removeCallbacks(replyStableRunnable)
    }

    fun insertTextAndSend(text: String, autoSend: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val inputNode = findEditableNode(root) ?: return false

        if (Prefs.isReadReplies(this)) {
            val snapshot = mutableListOf<String>()
            collectReadableTexts(root, snapshot)
            baselineTexts.clear()
            baselineTexts.addAll(snapshot.map { it.trim() })
            baselineTexts.add(text.trim())
            lastSentPrompt = text.trim()
            latestCandidate = ""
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
                if (Prefs.isReadReplies(this)) {
                    isMonitoringReply = true
                }
            }, 220)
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
                text == "send" || desc == "submit" || text == "submit"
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
