package com.voicetochat.app

import android.content.Context

object Prefs {
    private const val PREF_NAME = "voicetochat_prefs"
    private const val KEY_LANG = "speech_lang"
    private const val KEY_AUTO_SEND = "auto_send"
    private const val KEY_CONTINUOUS = "continuous"
    private const val KEY_READ_REPLIES = "read_replies"
    private const val KEY_BRIDGE_MODE = "bridge_mode"
    private const val KEY_BRIDGE_SPEAK = "bridge_speak"
    private const val KEY_BRIDGE_MAX_TURNS = "bridge_max_turns"

    fun getLanguage(context: Context): String =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LANG, "en-US") ?: "en-US"

    fun setLanguage(context: Context, lang: String) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_LANG, lang).apply()
    }

    fun isAutoSend(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SEND, true)

    fun setAutoSend(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_SEND, enabled).apply()
    }

    fun isContinuous(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_CONTINUOUS, true)

    fun setContinuous(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CONTINUOUS, enabled).apply()
    }

    fun isReadReplies(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_READ_REPLIES, true)

    fun setReadReplies(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_READ_REPLIES, enabled).apply()
    }

    fun isBridgeMode(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BRIDGE_MODE, false)

    fun setBridgeMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BRIDGE_MODE, enabled).apply()
    }

    fun isBridgeSpeak(context: Context): Boolean =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BRIDGE_SPEAK, true)

    fun setBridgeSpeak(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BRIDGE_SPEAK, enabled).apply()
    }

    fun getBridgeMaxTurns(context: Context): Int =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_BRIDGE_MAX_TURNS, 6)

    fun setBridgeMaxTurns(context: Context, turns: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_BRIDGE_MAX_TURNS, turns).apply()
    }
}
