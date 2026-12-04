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
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Active window is queried on demand when speech results arrive
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    fun insertTextAndSend(text: String, autoSend: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val inputNode = findEditableNode(root) ?: return false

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
            }, 180)
        }

        return true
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
