package com.voicetochat.app

import android.content.Context

object Prefs {
    private const val PREF_NAME = "voicetochat_prefs"
    private const val KEY_LANG = "speech_lang"
    private const val KEY_AUTO_SEND = "auto_send"
    private const val KEY_CONTINUOUS = "continuous"
    private const val KEY_READ_REPLIES = "read_replies"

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
}
