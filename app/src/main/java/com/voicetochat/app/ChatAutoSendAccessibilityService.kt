package com.voicetochat.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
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
    private var lastInputTopY = Int.MAX_VALUE

    private var pendingRelayText: String? = null
    private var pendingRelayTargetPkg: String? = null
    private var relayAttempts = 0

    private val ignoredExact = setOf(
        "chatgpt", "gemini", "new chat", "temporary chat", "message chatgpt",
        "ask gemini", "ask anything", "send", "stop", "stop generating", "copy",
        "regenerate", "good response", "bad response", "read aloud",
        "voice", "attach", "search", "reason", "today", "yesterday",
        "thinking", "thinking...", "searching", "searching...", "loading",
        "loading...", "memory updated", "get plus", "upgrade", "upgrade to plus",
        "gemini can make mistakes, so double-check it",
        "chatgpt can make mistakes. check important info."
    )

    private val ignoredPrefixes = listOf(
        "thought for ",
        "thinking for ",
        "searching the web",
        "analyzing ",
        "chatgpt ",
        "gemini "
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
                val collapsedBar = findCollapsedChatBar(root)
                if (collapsedBar != null) {
                    clickOrTapNode(collapsedBar)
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

        val screenHeight = resources.displayMetrics.heightPixels
        val topCutoffY = (screenHeight * 0.11f).toInt()
        val activeInput = findEditableNode(root)
        val inputRect = Rect()
        if (activeInput != null) {
            activeInput.getBoundsInScreen(inputRect)
            if (inputRect.top > topCutoffY) {
                lastInputTopY = inputRect.top
            }
        }
        val bottomCutoffY = if (lastInputTopY < screenHeight) lastInputTopY - 8 else (screenHeight * 0.85f).toInt()

        val visibleItems = mutableListOf<Pair<String, Rect>>()
        collectChatAreaTexts(root, topCutoffY, bottomCutoffY, visibleItems)

        var promptBottomY = topCutoffY
        for ((txt, r) in visibleItems) {
            if (txt.equals(lastSentPrompt, ignoreCase = true) ||
                (lastSentPrompt.length >= 10 && txt.contains(lastSentPrompt, ignoreCase = true))
            ) {
                if (r.bottom > promptBottomY) {
                    promptBottomY = r.bottom
                }
            }
        }

        val newTexts = visibleItems.filter { (txt, r) ->
            val norm = txt.trim()
            val lower = norm.lowercase()
            r.top >= promptBottomY - 10 &&
                norm.length >= 4 &&
                !baselineTexts.contains(norm) &&
                norm != lastSentPrompt &&
                !norm.equals(lastSentPrompt, ignoreCase = true) &&
                !ignoredExact.contains(lower) &&
                ignoredPrefixes.none { lower.startsWith(it) }
        }.map { it.first }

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
            mainHandler.postDelayed(replyStableRunnable, 650L)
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

    fun insertTextAndSend(text: String, autoSend: Boolean, isRetry: Boolean = false): Boolean {
        val root = rootInActiveWindow ?: return false
        val inputNode = findEditableNode(root)
        if (inputNode == null) {
            if (!isRetry) {
                val collapsedBar = findCollapsedChatBar(root)
                if (collapsedBar != null) {
                    clickOrTapNode(collapsedBar)
                    mainHandler.postDelayed({
                        insertTextAndSend(text, autoSend, true)
                    }, 300L)
                    return true
                }
            }
            return false
        }

        val pkg = root.packageName?.toString().orEmpty()
        activeSourcePkg = pkg

        val preInputRect = Rect()
        inputNode.getBoundsInScreen(preInputRect)
        if (preInputRect.top > 0) {
            lastInputTopY = preInputRect.top
        }

        if (Prefs.isReadReplies(this) || Prefs.isBridgeMode(this)) {
            val screenHeight = resources.displayMetrics.heightPixels
            val topCutoffY = (screenHeight * 0.11f).toInt()
            val bottomCutoffY = if (lastInputTopY < screenHeight) lastInputTopY - 8 else (screenHeight * 0.85f).toInt()
            val snapshot = mutableListOf<Pair<String, Rect>>()
            collectChatAreaTexts(root, topCutoffY, bottomCutoffY, snapshot)
            baselineTexts.clear()
            baselineTexts.addAll(snapshot.map { it.first.trim() })
            baselineTexts.add(text.trim())
            lastSentPrompt = text.trim()
            latestCandidate = ""
            spokenLength = 0
            hasStartedSpeaking = false
            monitorStartedAt = System.currentTimeMillis()
        }

        clickOrTapNode(inputNode)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        mainHandler.postDelayed({
            val freshRoot = rootInActiveWindow ?: return@postDelayed
            val activeInput = findEditableNode(freshRoot) ?: inputNode

            val existing = activeInput.text?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeInput.hintText?.toString()?.trim().orEmpty()
            } else ""
            val cleanExisting = if (existing == hint) "" else existing
            val combined = if (cleanExisting.isEmpty()) text else "$cleanExisting $text"

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
            }
            val setSuccess = activeInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

            if (!setSuccess) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("VoiceToChat", combined))
                activeInput.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }

            val inputRect = Rect()
            activeInput.getBoundsInScreen(inputRect)

            if (autoSend) {
                attemptSendWithRetries(inputRect, 0)
            }
        }, 90L)

        return true
    }

    private fun clickOrTapNode(node: AccessibilityNodeInfo) {
        val clicked = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (!clicked) {
            val r = Rect()
            node.getBoundsInScreen(r)
            tapCoordinates(r.centerX().toFloat(), r.centerY().toFloat())
        }
    }

    private fun findCollapsedChatBar(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null || !node.isVisibleToUser) return null
        if (node.isClickable && node.isEnabled) {
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val combined = "$desc $text"
            if (combined.contains("ask gemini") ||
                combined.contains("message chatgpt") ||
                combined.contains("ask anything") ||
                combined.contains("type a message") ||
                combined.contains("write a message")
            ) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findCollapsedChatBar(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun attemptSendWithRetries(inputRect: Rect, attempt: Int) {
        val delayMs = when (attempt) {
            0 -> 160L
            1 -> 240L
            else -> 300L
        }
        mainHandler.postDelayed({
            val freshRoot = rootInActiveWindow
            if (freshRoot != null) {
                val sendBtn = findSendButtonByLabelOrId(freshRoot)
                    ?: findRightmostComposerButton(freshRoot, inputRect)

                if (sendBtn != null) {
                    clickOrTapNode(sendBtn)
                    if (Prefs.isReadReplies(this) || Prefs.isBridgeMode(this)) {
                        isMonitoringReply = true
                    }
                    return@postDelayed
                }

                if (attempt < 2) {
                    attemptSendWithRetries(inputRect, attempt + 1)
                    return@postDelayed
                }

                val freshInput = findEditableNode(freshRoot)
                if (freshInput != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    freshInput.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                if (Prefs.isReadReplies(this) || Prefs.isBridgeMode(this)) {
                    isMonitoringReply = true
                }
            }
        }, delayMs)
    }

    private fun tapCoordinates(x: Float, y: Float) {
        if (x <= 0f || y <= 0f) return
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 40L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun collectChatAreaTexts(
        node: AccessibilityNodeInfo?,
        topCutoffY: Int,
        bottomCutoffY: Int,
        out: MutableList<Pair<String, Rect>>
    ) {
        if (node == null || !node.isVisibleToUser) return
        if (!node.isEditable) {
            val cls = node.className?.toString().orEmpty()
            if (!cls.contains("Button", ignoreCase = true) &&
                !cls.contains("EditText", ignoreCase = true)
            ) {
                val txt = node.text?.toString()?.trim()
                if (!txt.isNullOrEmpty()) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (r.top >= topCutoffY && r.bottom <= bottomCutoffY) {
                        if (out.none { it.first == txt }) {
                            out.add(txt to r)
                        }
                    }
                }
            }
        }
        for (i in 0 until node.childCount) {
            collectChatAreaTexts(node.getChild(i), topCutoffY, bottomCutoffY, out)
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

    private fun findSendButtonByLabelOrId(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isClickable && node.isEnabled && node.isVisibleToUser && !node.isEditable) {
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val viewId = node.viewIdResourceName?.lowercase().orEmpty()

            val matchesLabel = desc == "send" ||
                desc.contains("send message") ||
                desc.contains("send prompt") ||
                desc == "submit" ||
                desc.contains("submit") ||
                text == "send" ||
                text == "submit"
            val matchesId = viewId.endsWith("send") ||
                viewId.contains("send_btn") ||
                viewId.contains("send_button") ||
                viewId.contains("btn_send") ||
                viewId.contains("ib_send") ||
                viewId.contains("submit")

            if (matchesLabel || matchesId) {
                return node
            }
        }
        for (i in 0 until node.childCount) {
            val found = findSendButtonByLabelOrId(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findRightmostComposerButton(root: AccessibilityNodeInfo, inputRect: Rect): AccessibilityNodeInfo? {
        if (inputRect.isEmpty) return null
        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        collectComposerButtons(root, inputRect, candidates)
        return candidates.maxByOrNull { it.second.right }?.first
    }

    private fun collectComposerButtons(
        node: AccessibilityNodeInfo?,
        inputRect: Rect,
        out: MutableList<Pair<AccessibilityNodeInfo, Rect>>
    ) {
        if (node == null || !node.isVisibleToUser) return
        if (node.isClickable && node.isEnabled && !node.isEditable) {
            val r = Rect()
            node.getBoundsInScreen(r)
            val verticallyAligned = r.centerY() >= (inputRect.top - 80) && r.centerY() <= (inputRect.bottom + 80)
            val isRightSide = r.centerX() > inputRect.centerX()
            val isCompactButton = r.width() in 24..280 && r.height() in 24..280
            if (verticallyAligned && isRightSide && isCompactButton) {
                out.add(node to r)
            }
        }
        for (i in 0 until node.childCount) {
            collectComposerButtons(node.getChild(i), inputRect, out)
        }
    }
}
